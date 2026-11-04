package com.qpixel.edi.workspace;

import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.multipart.MultipartFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.io.MemoryUsageSetting;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.io.*;
import java.security.*;
import java.util.HexFormat;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Component
public class FileInspection {
    public static String documentName(String filename) {
        if (filename == null) return "Document";
        String name = filename.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "").strip();
        if (name.isBlank()) return "Document";
        return name.length() > 255 ? name.substring(0, 255) : name;
    }

    private final MalwareScanner scanner;
    private final int maxPages;
    private final long maxPixels;
    public FileInspection(MalwareScanner scanner,@Value("${app.documents.max-pages:500}") int maxPages,
            @Value("${app.documents.max-image-pixels:40000000}") long maxPixels) { this.scanner=scanner;this.maxPages=maxPages;this.maxPixels=maxPixels; }
    public record Info(String extension,int pages) {}
    public Info inspect(MultipartFile file) throws IOException {
        if(file.isEmpty() || file.getSize()>100L*1024*1024) bad("File must contain 1 byte to 100 MB");
        Path temp=Files.createTempFile("claims-inspect-",".bin");
        try {
            file.transferTo(temp);
            scanner.scan(temp);
            byte[] head;
            try(var input=Files.newInputStream(temp)){head=input.readNBytes(8);}
            if(head.length>=5 && new String(head,0,5,java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-")) {
                try(var pdf=PDDocument.load(temp.toFile(),MemoryUsageSetting.setupTempFileOnly())) {
                    if(pdf.isEncrypted()) bad("Encrypted PDFs must be decrypted before upload");
                    int count=pdf.getNumberOfPages();if(count<1 || count>maxPages) bad("PDF page count exceeds the configured limit");
                    for(var page:pdf.getPages()) {
                        var box=page.getMediaBox();
                        double pixels=box.getWidth()*box.getHeight()*Math.pow(300d/72,2);
                        if(!Double.isFinite(pixels) || box.getWidth()<=0 || box.getHeight()<=0 || pixels>maxPixels)
                            bad("PDF page dimensions exceed safe rendering limits");
                    }
                    return new Info(".pdf",count);
                } catch(org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException ex){bad("Password-protected PDF is not supported");}
            }
            try(var input=ImageIO.createImageInputStream(temp.toFile())) {
                var readers=ImageIO.getImageReaders(input);
                if(!readers.hasNext()) bad("Only valid PDF, JPEG and PNG files are accepted");
                var reader=readers.next();
                try {
                    reader.setInput(input);
                    String format=reader.getFormatName().toLowerCase();
                    if(!format.equals("png") && !format.equals("jpeg") && !format.equals("jpg")) bad("Only PDF, JPEG and PNG are supported");
                    if((long)reader.getWidth(0)*reader.getHeight(0)>maxPixels) bad("Image resolution exceeds the configured limit");
                    return new Info(format.equals("png") ? ".png" : ".jpg",1);
                } finally {reader.dispose();}
            }
        } catch(ResponseStatusException ex){throw ex;}
        catch(IOException|RuntimeException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid or unreadable document",ex);}
        finally {Files.deleteIfExists(temp);}
    }
    public static String sha256(Path path) throws IOException {
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            try(var in=Files.newInputStream(path)){byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1) digest.update(buffer,0,n);}
            return HexFormat.of().formatHex(digest.digest());
        } catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
    public static String sha256(String value) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
    private static void bad(String message){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
}
