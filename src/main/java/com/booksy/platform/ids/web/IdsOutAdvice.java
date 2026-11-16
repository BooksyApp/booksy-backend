package com.booksy.platform.ids.web;

import java.util.HashMap;
import java.util.Map;

import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/** Applies {@link IdsOut}: flips the ids of a JSON response body before anything else sees it. */
@ControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class IdsOutAdvice implements ResponseBodyAdvice<Object> {

    private final PublicIdFlipper flipper;

    public IdsOutAdvice(PublicIdFlipper flipper) {
        this.flipper = flipper;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return MappingJackson2HttpMessageConverter.class.isAssignableFrom(converterType) && spec(returnType) != null;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
            Class<? extends HttpMessageConverter<?>> converterType, ServerHttpRequest request, ServerHttpResponse response) {
        IdsOut spec = spec(returnType);
        if (body == null || spec == null || spec.skip()) return body;
        if (body instanceof org.springframework.http.ProblemDetail || body instanceof CharSequence) return body;
        if (body instanceof java.util.Collection<?> c && !c.isEmpty() && c.stream().allMatch(x -> x instanceof Number)) {
            // A bare list of ids (e.g. the services assigned to a staff member): ids of value().
            Map<String, Object> wrapped = flipper.flip(Map.of("ids", body), null, Map.of("ids", spec.value()));
            return wrapped.get("ids");
        }
        Map<String, PublicIdKind> keys = new HashMap<>();
        for (IdsOut.Key k : spec.keys()) keys.put(k.name(), k.kind());
        Map<String, PublicIdKind> nested = new HashMap<>();
        for (IdsOut.Nest n : spec.nested()) nested.put(n.key(), n.kind());
        return flipper.flip(body, spec.value(), keys, nested);
    }

    static IdsOut spec(MethodParameter returnType) {
        IdsOut m = returnType.getMethodAnnotation(IdsOut.class);
        return m != null ? m : returnType.getContainingClass().getAnnotation(IdsOut.class);
    }
}
