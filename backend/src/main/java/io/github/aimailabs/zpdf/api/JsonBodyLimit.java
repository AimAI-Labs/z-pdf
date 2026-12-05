package io.github.aimailabs.zpdf.api;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;

import io.github.aimailabs.zpdf.error.ApiProblem;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

@ControllerAdvice
public class JsonBodyLimit extends RequestBodyAdviceAdapter {
    private static final long LIMIT = 2L * 1024 * 1024;

    @Override
    public boolean supports(MethodParameter parameter, Type type,
            Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage input, MethodParameter parameter, Type type,
            Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        if (input.getHeaders().getContentLength() > LIMIT) {
            throw tooLarge();
        }

        InputStream body = new FilterInputStream(input.getBody()) {
            private long remaining = LIMIT;

            @Override
            public int read() throws IOException {
                int value = in.read();
                if (value >= 0) {
                    consume(1);
                }
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int count = in.read(buffer, offset, (int) Math.min(length, remaining + 1));
                if (count > 0) {
                    consume(count);
                }
                return count;
            }

            private void consume(int count) {
                remaining -= count;
                if (remaining < 0) {
                    throw tooLarge();
                }
            }
        };

        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return body;
            }

            @Override
            public HttpHeaders getHeaders() {
                return input.getHeaders();
            }
        };
    }

    private static ApiProblem tooLarge() {
        return new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "REQUEST_TOO_LARGE", "The request body is too large.");
    }
}
