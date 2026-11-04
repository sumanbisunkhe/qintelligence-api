package com.qpixel.edi.workspace;

import java.util.*;
import tools.jackson.databind.JsonNode;

/** Compares saved page text, falling back to machine layout for the first review. */
final class ReviewChanges {
    private ReviewChanges() {}
    static List<Map<String,Object>> compare(JsonNode before, JsonNode after) {
        var previous=pages(before);
        var current=pages(after);
        var numbers=new TreeSet<Integer>(); numbers.addAll(previous.keySet()); numbers.addAll(current.keySet());
        var changes=new ArrayList<Map<String,Object>>();
        for(int page:numbers) {
            String oldText=previous.getOrDefault(page,"");
            String newText=current.getOrDefault(page,"");
            if(!oldText.equals(newText)) changes.add(Map.of("page",page,"before",oldText,"after",newText));
        }
        return changes;
    }
    private static Map<Integer,String> pages(JsonNode data) {
        var fields=data.path("fields");
        var layout=fields.path("reviewedLayout").path("value");
        if(!layout.path("pages").isArray()) layout=fields.path("layout").path("value");
        var result=new LinkedHashMap<Integer,String>();
        for(var page:layout.path("pages")) {
            var blocks=page.path("blocks");
            if(!blocks.isArray() || blocks.isEmpty()) blocks=page.path("lines");
            var texts=new ArrayList<String>();
            for(var block:blocks) texts.add(block.path("text").asText(""));
            result.put(page.path("page").asInt(),String.join("\n\n",texts));
        }
        return result;
    }
}
