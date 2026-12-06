package ru.iopump.qa.allure.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.servlet.ServletException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The handler for Spring MVC errors keeps the status, the headers and the problem format. */
class GlobalExceptionHandlerStatusTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/run");

    @Test
    @DisplayName("should keep 415 and the Accept header for an unsupported media type")
    void unsupportedMediaType() {
        final var response = handler.handleServletException(new HttpMediaTypeNotSupportedException(
            MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON)), request);

        assertThat(response.getStatusCode().value()).isEqualTo(415);
        assertThat(response.getHeaders().getAccept()).containsExactly(MediaType.APPLICATION_JSON);
        final ProblemDetail body = response.getBody();
        assertThat(body.getStatus()).isEqualTo(415);
        assertThat(body.getTitle()).isEqualTo("Unsupported Media Type");
        assertThat(body.getInstance().toString()).isEqualTo("/api/run");
    }

    @Test
    @DisplayName("should keep 405 and the Allow header for a wrong method")
    void methodNotAllowed() {
        final var response = handler.handleServletException(
            new HttpRequestMethodNotSupportedException("DELETE", List.of("GET", "POST")), request);

        assertThat(response.getStatusCode().value()).isEqualTo(405);
        assertThat(response.getHeaders().getAllow()).contains(HttpMethod.GET, HttpMethod.POST);
    }

    @Test
    @DisplayName("should keep 404 for an unknown resource and 400 for a missing header")
    void notFoundAndMissingHeader() throws Exception {
        assertThat(handler.handleServletException(new NoResourceFoundException(HttpMethod.GET, "/api/run/x", "api/run/x"),
            request).getStatusCode().value()).isEqualTo(404);
        final var parameter = new org.springframework.core.MethodParameter(
            GlobalExceptionHandlerStatusTest.class.getDeclaredMethod("sample", String.class), 0);
        assertThat(handler.handleServletException(new MissingRequestHeaderException("X-Test", parameter), request)
            .getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("should answer 500 for a servlet exception without a status")
    void plainServletException() {
        assertThat(handler.handleServletException(new ServletException("boom"), request).getStatusCode().value())
            .isEqualTo(500);
    }

    @SuppressWarnings("unused")
    private static void sample(String header) {
    }
}
