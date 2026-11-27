package com.qpixel.edi.workspace;

import com.qpixel.edi.entity.*;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.impl.LocalStorageService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.io.MemoryUsageSetting;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

@RestController @RequestMapping("/api/v1/captures")
public class CaptureController {
    @PersistenceContext
    private EntityManager entityManager;
    private final JdbcTemplate jdbc;private final DocumentRepository documents;private final LocalStorageService storage;
    private final FileInspection inspection;private final ClaimsController claims;private final ProcessingJobs jobs;private final AuditService audit;
    private final int maxPages;
    public CaptureController(JdbcTemplate jdbc,DocumentRepository documents,LocalStorageService storage,FileInspection inspection,
            ClaimsController claims,ProcessingJobs jobs,AuditService audit,@org.springframework.beans.factory.annotation.Value("${app.documents.max-pages:500}") int maxPages) {
        this.jdbc=jdbc;this.documents=documents;this.storage=storage;this.inspection=inspection;this.claims=claims;this.jobs=jobs;this.audit=audit;this.maxPages=maxPages;
    }
    public record Start(@Size(max=100) String claimId,@Size(max=100) String documentType,UUID existingDocumentId) {
        public Start(String claimId,String documentType) { this(claimId,documentType,null); }
    }
    static boolean supporting(String type) {
        return type!=null && Set.of("supporting","supporting only","supporting document","supporting documents").contains(type.strip().toLowerCase(Locale.ROOT).replaceAll("[_-]+"," ").replaceAll("\\s+"," "));
    }

    UUID finalizeScans(List<MultipartFile> files, String documentType, UUID mainDocumentId) throws IOException {
        UUID captureId = createCapture(documentType, mainDocumentId).getId();
        for (var file : files) add(captureId, file, null);
        // Adding pages updates the draft version through JDBC in the same transaction.
        var capture = documents.findById(captureId).orElseThrow();
        entityManager.refresh(capture);
        return finish(captureId, capture.getCaptureVersion()).getId();
    }
    public record Edit(@NotNull UUID id,@Min(0) @Max(270) int rotation,boolean excluded) {}
    public record PageEdits(@Min(0) long expectedVersion,@NotEmpty @Size(max=500) List<@Valid Edit> pages) {}
    @PostMapping @Transactional public Document start(@Valid @RequestBody Start input) {
        Document existing=null;
        if(supporting(input.documentType())) {
            if(input.existingDocumentId()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select an existing document for a supporting upload");
            com.qpixel.edi.auth.DocumentAccess.require(jdbc,input.existingDocumentId());
            existing=documents.findById(input.existingDocumentId()).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Existing document not found"));
            if(existing.isArchived()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Archived documents cannot receive supporting documents");
        } else if(input.existingDocumentId()!=null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Only supporting uploads can link an existing document");
        return createCapture(input.documentType(), input.existingDocumentId());
    }
    private Document createCapture(String documentType, UUID mainDocumentId) {
        UUID id=UUID.randomUUID();var doc=new Document(id,DocumentType.fromValue(documentType),null,DocumentStatus.DRAFT);
        doc.setDocumentTypeRaw(documentType==null ? null : documentType.strip());
        doc.setCaptureState("OPEN");doc.setProgress(0);doc.setPageCount(0);
        doc.setSupportingDocumentId(mainDocumentId);
        documents.saveAndFlush(doc);audit.record("CAPTURE_STARTED",id,Map.of("documentType",Objects.toString(documentType,"")));return doc;
    }
    public record SavedCapture(UUID id,String documentName,String documentType,String claimId,String claimNumber,String claimantName,int pageCount,java.time.OffsetDateTime updatedAt) {}
    @GetMapping public List<SavedCapture> saved(@RequestParam(defaultValue="") String q) {
        return searchDocuments(q,true);
    }
    @GetMapping("/existing") public List<SavedCapture> existing(@RequestParam(defaultValue="") String q) {
        return searchDocuments(q,false);
    }
    private List<SavedCapture> searchDocuments(String q,boolean unfinished) {
        String query=q.strip().toLowerCase(Locale.ROOT);
        if(!query.matches("[0-9a-f-]{0,36}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Search using a document ID or part of an ID");
        return jdbc.query("""
            SELECT d.id,d.document_name,d.document_type_raw,d.claim_id,c.claim_number,c.claimant_name,d.updated_at,
              (SELECT count(*) FROM capture_pages p WHERE p.document_id=d.id) AS saved_pages
            FROM documents d LEFT JOIN claim_cases c ON c.id=d.claim_id
            WHERE (? = false OR d.capture_state='OPEN') AND d.archived=false
              AND lower(CAST(d.id AS VARCHAR)) LIKE ?
              AND (CAST(? AS VARCHAR) IS NULL OR EXISTS (SELECT 1 FROM document_custody custody WHERE custody.document_id=d.id AND lower(custody.holder)=?)
                   OR (? = true AND d.capture_state='OPEN' AND EXISTS (SELECT 1 FROM audit_events a WHERE a.resource_id=CAST(d.id AS VARCHAR) AND a.action='CAPTURE_STARTED' AND lower(a.actor)=?)))
            """ + com.qpixel.edi.auth.DocumentAccess.forwardedFilter() + " " + """
            ORDER BY d.updated_at DESC,d.id LIMIT 10
            """,(rs,n)->new SavedCapture(rs.getObject("id",UUID.class),rs.getString("document_name"),rs.getString("document_type_raw"),rs.getString("claim_id"),rs.getString("claim_number"),rs.getString("claimant_name"),rs.getInt("saved_pages"),rs.getObject("updated_at",java.time.OffsetDateTime.class)),unfinished,"%"+query+"%",com.qpixel.edi.auth.DocumentAccess.viewer(),com.qpixel.edi.auth.DocumentAccess.viewer(),unfinished,com.qpixel.edi.auth.DocumentAccess.viewer());
    }
    @GetMapping("/{id}") public Map<String,Object> get(@PathVariable UUID id) {
        var doc=documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Capture not found"));
        return Map.of("document",doc,"pages",jdbc.queryForList("SELECT id,source_page,ordinal,rotation,excluded FROM capture_pages WHERE document_id=? ORDER BY ordinal",id));
    }
    private void lockOpen(UUID id) {
        var rows=jdbc.queryForList("SELECT capture_state,archived FROM documents WHERE id=? FOR UPDATE",id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Capture not found");
        if(!"OPEN".equals(rows.get(0).get("capture_state")) || Boolean.TRUE.equals(rows.get(0).get("archived"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Capture is already finalized or archived");
    }
    @PostMapping("/{id}/pages") @Transactional
    public Map<String,Object> add(@PathVariable UUID id,@RequestParam MultipartFile file,@RequestHeader(value="Idempotency-Key",required=false) String requestKey) throws IOException {
        lockOpen(id);
        if(requestKey!=null && (requestKey.isBlank() || requestKey.length()>100)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid upload key");
        if(requestKey!=null && !jdbc.queryForList("SELECT sha256 FROM capture_uploads WHERE document_id=? AND request_key=?",id,requestKey).isEmpty()) return get(id);
        var info=inspection.inspect(file);
        Integer count=jdbc.queryForObject("SELECT count(*) FROM capture_pages WHERE document_id=?",Integer.class,id);
        if(count+info.pages()>maxPages) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Capture exceeds page limit");
        Path path=storage.saveOriginal(file,UUID.randomUUID());String hash=FileInspection.sha256(path);
        jdbc.update("UPDATE documents SET document_name=? WHERE id=? AND document_name IS NULL",FileInspection.documentName(file.getOriginalFilename()),id);
        for(int n=1;n<=info.pages();n++) jdbc.update("INSERT INTO capture_pages(id,document_id,source_path,source_sha256,source_page,ordinal) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),id,path.toString(),hash,n,count+n);
        jdbc.update("UPDATE documents SET page_count=?,capture_version=capture_version+1,updated_at=now() WHERE id=?",count+info.pages(),id);
        if(requestKey!=null) jdbc.update("INSERT INTO capture_uploads(document_id,request_key,sha256) VALUES (?,?,?)",id,requestKey,hash);
        audit.record("CAPTURE_PAGES_ADDED",id,Map.of("pages",info.pages(),"sha256",hash));return get(id);
    }
    @PutMapping("/{id}/pages") @Transactional
    public Map<String,Object> edit(@PathVariable UUID id,@Valid @RequestBody PageEdits input) {
        lockOpen(id);
        var actual=new HashSet<>(jdbc.query("SELECT id FROM capture_pages WHERE document_id=?",(rs,n)->rs.getObject(1,UUID.class),id));
        var requested=new HashSet<UUID>();for(var page:input.pages()) {
            if(page.rotation()%90!=0 || !requested.add(page.id())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid rotation or duplicate page");
        }
        if(!actual.equals(requested)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Include every capture page exactly once");
        int changed=jdbc.update("UPDATE documents SET capture_version=capture_version+1,updated_at=now() WHERE id=? AND capture_version=?",id,input.expectedVersion());
        if(changed!=1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Capture changed; reload pages");
        jdbc.update("UPDATE capture_pages SET ordinal=ordinal+10000 WHERE document_id=?",id);
        int ordinal=0;for(var page:input.pages()) jdbc.update("UPDATE capture_pages SET ordinal=?,rotation=?,excluded=? WHERE id=? AND document_id=?",++ordinal,page.rotation(),page.excluded(),page.id(),id);
        audit.record("CAPTURE_PAGES_EDITED",id,Map.of("pages",input.pages()));return get(id);
    }
    @PostMapping("/{id}/finalize") @Transactional
    public Document finish(@PathVariable UUID id,@RequestHeader("If-Match") long expectedVersion) throws IOException {
        lockOpen(id);
        var doc=documents.findById(id).orElseThrow();
        if(doc.getCaptureVersion()!=expectedVersion) throw new ResponseStatusException(HttpStatus.CONFLICT,"Capture changed; reload before finishing");
        var pages=jdbc.queryForList("SELECT * FROM capture_pages WHERE document_id=? AND excluded=false ORDER BY ordinal",id);
        if(pages.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Add at least one page");
        Document target=doc;
        if(doc.getSupportingDocumentId()!=null) {
            UUID targetId=doc.getSupportingDocumentId();
            com.qpixel.edi.auth.DocumentAccess.require(jdbc,targetId);
            // Use the worker's lock key so a live OCR publication cannot overwrite a merge.
            long key=targetId.getMostSignificantBits() ^ targetId.getLeastSignificantBits();
            if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)",Boolean.class,key)))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Existing document is processing; try again after it finishes");
            jdbc.queryForList("SELECT id FROM documents WHERE id=? FOR UPDATE",targetId);
            target=documents.findById(targetId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Existing document not found"));
            if(target.isArchived() || target.isLegalHold() || "OPEN".equals(target.getCaptureState()) || target.getOriginalPath()==null)
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Choose a finalized, available document without a legal hold");
        }
        final boolean merging=target!=doc;
        Path assembled=storage.directory("assembled").resolve(target.getId()+"-"+UUID.randomUUID()+".pdf");
        try(var output=new PDDocument(MemoryUsageSetting.setupTempFileOnly())) {
            if(merging) {
                Path original=Path.of(target.getOriginalPath());
                if(target.getOriginalSha256()!=null && !FileInspection.sha256(original).equals(target.getOriginalSha256()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,"Existing document integrity check failed");
                appendOriginal(output,original);
            }
            if(output.getNumberOfPages()+pages.size()>maxPages)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Combined document exceeds page limit");
            var hashes=new HashSet<String>();
            for(var row:pages) {
                Path source=Path.of(row.get("source_path").toString());
                if(hashes.add(source.toString()) && !FileInspection.sha256(source).equals(row.get("source_sha256"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Source integrity check failed");
                PDPage page;
                if(source.toString().endsWith(".pdf")) {
                    try(var input=PDDocument.load(source.toFile(),MemoryUsageSetting.setupTempFileOnly())) {
                        var sourcePage=input.getPage(((Number)row.get("source_page")).intValue()-1);
                        page=PdfPageCopy.append(output,sourcePage);
                    }
                } else {
                    var image=ImageIO.read(source.toFile());
                    page=new PDPage(new PDRectangle(image.getWidth()*72f/300,image.getHeight()*72f/300));output.addPage(page);
                    var embedded=LosslessFactory.createFromImage(output,image);
                    try(var stream=new PDPageContentStream(output,page)) {stream.drawImage(embedded,0,0,page.getMediaBox().getWidth(),page.getMediaBox().getHeight());}
                }
                page.setRotation((page.getRotation()+((Number)row.get("rotation")).intValue())%360);
            }
            output.save(assembled.toFile());
            target.setPageCount(output.getNumberOfPages());
        }
        target.setOriginalPath(assembled.toString());target.setOriginalSha256(FileInspection.sha256(assembled));
        target.setCaptureState("FINALIZED");target.setStatus(DocumentStatus.QUEUED);target.setProgress(0);
        target.setCaptureVersion(target.getCaptureVersion()+1);
        if(merging) {
            target.setJsonPath(null);target.setMachineJsonPath(null);target.setSearchablePdfPath(null);target.setCompletedPath(null);
            target.setReviewState("PENDING_REVIEW");target.setReviewVersion(target.getReviewVersion()+1);
            jdbc.update("DELETE FROM document_fields WHERE document_id=?",target.getId());
            doc.setCaptureState("FINALIZED");doc.setArchived(true);documents.saveAndFlush(doc);
            audit.record("SUPPORTING_DOCUMENTS_MERGED",target.getId(),Map.of("captureId",id,"addedPages",pages.size(),"totalPages",target.getPageCount()));
        }
        documents.saveAndFlush(target);jobs.enqueue(target.getId());
        audit.record("CAPTURE_FINALIZED",target.getId(),Map.of("pages",target.getPageCount(),"sha256",target.getOriginalSha256()));return target;
    }
    private void appendOriginal(PDDocument output,Path source) throws IOException {
        if(source.toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            try(var input=PDDocument.load(source.toFile(),MemoryUsageSetting.setupTempFileOnly())) {
                for(var page:input.getPages()) PdfPageCopy.append(output,page);
            }
        } else {
            var image=ImageIO.read(source.toFile());
            if(image==null) throw new ResponseStatusException(HttpStatus.CONFLICT,"Existing document cannot be read");
            var page=new PDPage(new PDRectangle(image.getWidth()*72f/300,image.getHeight()*72f/300));output.addPage(page);
            var embedded=LosslessFactory.createFromImage(output,image);
            try(var stream=new PDPageContentStream(output,page)) {stream.drawImage(embedded,0,0,page.getMediaBox().getWidth(),page.getMediaBox().getHeight());}
        }
    }
    @GetMapping("/{id}/pages/{pageId}/image") public org.springframework.http.ResponseEntity<byte[]> preview(@PathVariable UUID id,@PathVariable UUID pageId) throws IOException {
        var rows=jdbc.queryForList("SELECT source_path,source_page FROM capture_pages WHERE document_id=? AND id=?",id,pageId);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Page not found");
        var row=rows.get(0);Path source=Path.of(row.get("source_path").toString());java.awt.image.BufferedImage image;
        if(source.toString().endsWith(".pdf")) try(var pdf=PDDocument.load(source.toFile(),MemoryUsageSetting.setupTempFileOnly())) {
            image=new org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImageWithDPI(((Number)row.get("source_page")).intValue()-1,90);
        } else image=ImageIO.read(source.toFile());
        var out=new java.io.ByteArrayOutputStream();ImageIO.write(image,"png",out);
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).contentType(org.springframework.http.MediaType.IMAGE_PNG).body(out.toByteArray());
    }
}
