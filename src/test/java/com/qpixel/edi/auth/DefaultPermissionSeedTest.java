package com.qpixel.edi.auth;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DefaultPermissionSeedTest {
    @Test void containsRequestedModulesAndFortyIdempotentPermissionDefinitions() throws Exception {
        String sql;
        try(var input=getClass().getResourceAsStream("/db/local-schema.sql")) {
            assertNotNull(input);sql=new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
        for(var entry:Map.of("claims","Claims","records","Records","manual","Manual","users","Users","categories","Categories","document_types","Document Types","roles","Roles","permissions","Permissions").entrySet())
            assertTrue(sql.contains("'"+entry.getKey()+"','"+entry.getValue()+"'"),"Missing module: "+entry.getValue());
        String seed=sql.substring(sql.indexOf("-- Requested default module permission catalog.")).split("\n@@",2)[0];
        var actual=new HashSet<String>();var matches=Pattern.compile("SELECT '([a-z_]+\\.[a-z_]+)','").matcher(seed);
        while(matches.find()) actual.add(matches.group(1));
        var expected=new HashSet<>(List.of("documents.view","documents.view_all","documents.edit","documents.archive","documents.rename","documents.download","documents.audit","documents.summary","documents.review","records.view","records.view_all","records.history","records.history_all","records.transfer","documents.capture"));
        for(String module:List.of("users","categories","roles","permissions","document_types"))
            for(String action:List.of("create","view","view_all","edit","delete")) expected.add(module+"."+action);
        assertEquals(40,expected.size());assertEquals(expected,actual);
        assertEquals(40,seed.split("ON CONFLICT\\(code\\) DO NOTHING;",-1).length-1);
        assertFalse(seed.contains("INSERT INTO role_permissions"));
        assertFalse(seed.contains("DELETE FROM"));
    }
}
