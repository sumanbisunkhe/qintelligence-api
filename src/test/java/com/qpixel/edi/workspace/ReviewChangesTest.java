package com.qpixel.edi.workspace;

import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ReviewChangesTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private tools.jackson.databind.JsonNode snapshot(String key,String first,String second,boolean lines) {
        String blocks=lines ? "lines" : "blocks";
        return mapper.valueToTree(Map.of("fields",Map.of(key,Map.of("value",Map.of("pages",List.of(
                Map.of("page",1,blocks,List.of(Map.of("text",first))),
                Map.of("page",2,blocks,List.of(Map.of("text",second)))))))));
    }
    @Test void comparesFirstCorrectionWithMachineTextAndOnlyReturnsChangedPages() {
        var changes=ReviewChanges.compare(snapshot("layout","OCR","Unchanged",true),snapshot("reviewedLayout","Corrected","Unchanged",false));
        assertEquals(List.of(Map.of("page",1,"before","OCR","after","Corrected")),changes);
    }
    @Test void comparesLaterCorrectionsWithPreviousReviewedVersion() {
        var changes=ReviewChanges.compare(snapshot("reviewedLayout","First correction","Old second",false),snapshot("reviewedLayout","First correction","New second",false));
        assertEquals(List.of(Map.of("page",2,"before","Old second","after","New second")),changes);
    }
    @Test void markingAnUnchangedPageReviewedDoesNotInventTextChanges() {
        var data=snapshot("reviewedLayout","First","Second",false);
        assertTrue(ReviewChanges.compare(data,data).isEmpty());
    }
}
