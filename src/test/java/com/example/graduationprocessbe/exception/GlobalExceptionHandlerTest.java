package com.example.graduationprocessbe.exception;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.graduationprocessbe.dto.ApiResponseWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

@DisplayName("GlobalExceptionHandler và các exception")
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    void dummy(String s) {}

    @Nested
    @DisplayName("Handler")
    class Handlers {
        @Test
        @DisplayName("IllegalArgument -> 400")
        void illegalArgument() {
            ResponseEntity<ApiResponseWrapper<String>> r = handler.invalidWorkflowInput(new IllegalArgumentException("bad"));
            assertEquals(HttpStatus.BAD_REQUEST, r.getStatusCode());
            assertEquals("INVALID_INPUT", r.getBody().getCode());
            assertEquals("bad", r.getBody().getMessage());
        }

        @Test
        @DisplayName("AccessDenied -> 403, Authentication -> 401, DataIntegrity -> 409")
        void security() {
            assertEquals(HttpStatus.FORBIDDEN, handler.handleAccessDenied(new AccessDeniedException("x")).getStatusCode());
            assertEquals(HttpStatus.UNAUTHORIZED, handler.authenticationFailure(new BadCredentialsException("x")).getStatusCode());
            assertEquals(HttpStatus.CONFLICT, handler.invalidReference(new DataIntegrityViolationException("x")).getStatusCode());
        }

        @Test
        @DisplayName("DocumentGeneration / ResourceNotFound / Application / Generic")
        void others() {
            when(request.getRequestURI()).thenReturn("/p");
            assertEquals("DOCUMENT_GENERATION_FAILED",
                    handler.handleDocumentGeneration(new DocumentGenerationException("m"), request).getBody().getCode());
            ResponseEntity<ApiResponseWrapper<String>> nf = handler.handleResourceNotFound(new ResourceNotFoundException("nf"), request);
            assertEquals(HttpStatus.NOT_FOUND, nf.getStatusCode());
            ResponseEntity<ApiResponseWrapper<String>> app = handler.handleApplicationException(
                    new ApplicationException("C", "msg", HttpStatus.CONFLICT), request);
            assertEquals(HttpStatus.CONFLICT, app.getStatusCode());
            assertEquals("C", app.getBody().getCode());
            ResponseEntity<ApiResponseWrapper<String>> g = handler.handleGenericException(new RuntimeException("boom"), request);
            assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, g.getStatusCode());
            assertEquals("boom", g.getBody().getData());
        }

        @Test
        @DisplayName("Validation: MethodArgumentNotValid, ConstraintViolation, loại khác, rỗng")
        void validation() throws Exception {
            BeanPropertyBindingResult br = new BeanPropertyBindingResult(new Object(), "o");
            br.addError(new FieldError("o", "f", "must not be blank"));
            MethodArgumentNotValidException mex = new MethodArgumentNotValidException(
                    new org.springframework.core.MethodParameter(
                            GlobalExceptionHandlerTest.class.getDeclaredMethod("dummy", String.class), 0), br);
            assertEquals("must not be blank", handler.handleValidationExceptions(mex).getBody().getMessage());

            ConstraintViolation<?> cv = mock(ConstraintViolation.class);
            when(cv.getMessage()).thenReturn("too long");
            Set<ConstraintViolation<?>> violations = Set.of(cv);
            assertEquals("too long",
                    handler.handleValidationExceptions(new ConstraintViolationException(violations)).getBody().getMessage());
            assertEquals("Validation failed",
                    handler.handleValidationExceptions(new ConstraintViolationException(Set.of())).getBody().getMessage());
            assertEquals("Unknown validation error",
                    handler.handleValidationExceptions(new RuntimeException("x")).getBody().getMessage());
        }
    }

    @Test
    @DisplayName("ApplicationException từ ResponseDetails; ResponseDetails & DocumentGenerationException")
    void exceptions() {
        ApplicationException ex = new ApplicationException(ResponseDetails.DATA_EXISTED);
        assertEquals("DATA_EXISTED", ex.getErrorCode());
        assertEquals(HttpStatus.CONFLICT, ex.getStatus());
        assertEquals("Data already exists", ex.getMessage());
        assertEquals(HttpStatus.NOT_FOUND, ResponseDetails.valueOf("NOT_FOUND").getHttpStatus());
        Throwable cause = new RuntimeException("c");
        assertSame(cause, new DocumentGenerationException("m", cause).getCause());
    }
}
