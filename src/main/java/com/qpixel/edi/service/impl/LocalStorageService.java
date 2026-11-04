package com.qpixel.edi.service.impl;

import com.qpixel.edi.service.StorageService;
import com.qpixel.edi.workspace.FileInspection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.UUID;

/** Private immutable filesystem storage. Production requires an encrypted persistent
 * volume and a backup policy; this directory is never served as static content. */
@Service
public class LocalStorageService implements StorageService {
    private final Path base;
    private final FileInspection inspection;
    public LocalStorageService(@Value("${app.storage.root:storage}") String root,FileInspection inspection) {
        base=Path.of(root).toAbsolutePath().normalize();this.inspection=inspection;
    }
    public Path saveOriginal(MultipartFile file,UUID id) throws IOException {
        var info=inspection.inspect(file);
        Path dst=directory("documents").resolve(id+info.extension());
        // A source object is written once, never replaced.
        try(var in=file.getInputStream()){Files.copy(in,dst);}
        return dst;
    }
    public Path saveExtractedJson(UUID id,String json) throws IOException {return write("extracted",id+"-"+UUID.randomUUID()+".json",json);}
    public Path saveCompletedJson(UUID id,String json) throws IOException {return write("completed",id+"-"+UUID.randomUUID()+".json",json);}
    public Path saveCompressedExtractedJson(UUID id,byte[] bytes) throws IOException {
        Path dst=directory("extracted").resolve(id+"-"+UUID.randomUUID()+".json.gz");Files.write(dst,bytes,StandardOpenOption.CREATE_NEW);return dst;
    }
    private Path write(String kind,String name,String json) throws IOException {
        Path dst=directory(kind).resolve(name);Files.writeString(dst,json,StandardOpenOption.CREATE_NEW);return dst;
    }
    public Path directory(String kind) throws IOException {
        LocalDate now=LocalDate.now(java.time.ZoneOffset.UTC);
        Path dir=base.resolve(kind).resolve(String.valueOf(now.getYear())).resolve(String.format("%02d",now.getMonthValue()));
        Files.createDirectories(dir);return dir;
    }
    public void delete(String name) {
        if(name==null || name.isBlank()) return;
        Path path=Path.of(name).toAbsolutePath().normalize();
        if(!path.startsWith(base)) throw new IllegalArgumentException("Path is outside private storage");
        try{Files.deleteIfExists(path);}catch(IOException ex){throw new IllegalStateException("File deletion failed",ex);}
    }
}
