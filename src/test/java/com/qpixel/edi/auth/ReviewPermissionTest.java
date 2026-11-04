package com.qpixel.edi.auth;

import com.qpixel.edi.workspace.ReviewController;
import com.qpixel.edi.workspace.ReviewService;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReviewPermissionTest {
    @Test void editorsCanSaveCorrectionsButCannotApproveOrRename() throws Exception {
        var permissions=mock(PermissionService.class);
        var auth=mock(Authentication.class);
        when(permissions.has(auth,"documents.edit")).thenReturn(true);
        var reviews=mock(ReviewService.class);
        var controller=new ReviewController(reviews,mock(JdbcTemplate.class),new ObjectMapper(),permissions);
        var id=UUID.randomUUID(); var page=Map.<String,Object>of("page",1);
        controller.savePage(id,1,new ReviewController.PageReview(0,false,page),auth);
        verify(reviews).savePage(id,1,0,false,page);
        assertThrows(ResponseStatusException.class,()->controller.savePage(id,1,new ReviewController.PageReview(0,true,page),auth));
        assertEquals("documents.rename",PermissionService.required("PATCH","/api/v1/documents/123/name"));
        verifyNoMoreInteractions(reviews);
    }
    @Test void reviewersCanApproveWithoutChangingContent() throws Exception {
        var permissions=mock(PermissionService.class); var auth=mock(Authentication.class);
        when(permissions.has(auth,"documents.review")).thenReturn(true);
        var reviews=mock(ReviewService.class);
        var controller=new ReviewController(reviews,mock(JdbcTemplate.class),new ObjectMapper(),permissions);
        var id=UUID.randomUUID();
        controller.savePage(id,1,new ReviewController.PageReview(0,true,null),auth);
        verify(reviews).savePage(id,1,0,true,null);
        assertThrows(ResponseStatusException.class,()->controller.savePage(id,1,new ReviewController.PageReview(0,true,Map.of("page",1)),auth));
        assertThrows(ResponseStatusException.class,()->controller.savePage(id,1,new ReviewController.PageReview(0,false,null),auth));
        verifyNoMoreInteractions(reviews);
    }
}
