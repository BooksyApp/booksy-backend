package com.booksy.platform.ids.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdNotFoundException;
import com.booksy.platform.ids.api.PublicIds;

/**
 * Resolves {@link IdOf} parameters ({@code @PathVariable}/{@code @RequestParam} long ids) before
 * Spring's own resolvers see them: a plain number passes through, a canonical UUID becomes the
 * internal id, anything else is a 400 and an unknown UUID a 404.
 *
 * It must run FIRST: going through the conversion service instead, a failed parse falls back to
 * the default number editor, which accepts {@code 0x11}/{@code #11} and hides the 404.
 */
public class IdOfArgumentResolver implements HandlerMethodArgumentResolver {

    private final PublicIds publicIds;

    public IdOfArgumentResolver(PublicIds publicIds) {
        this.publicIds = publicIds;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        Class<?> t = parameter.getParameterType();
        return parameter.hasParameterAnnotation(IdOf.class)
                && (t == Long.class || t == long.class || t == Integer.class || t == int.class);
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mav, NativeWebRequest request,
            WebDataBinderFactory binderFactory) {
        String raw;
        boolean required;
        PathVariable pv = parameter.getParameterAnnotation(PathVariable.class);
        RequestParam rp = parameter.getParameterAnnotation(RequestParam.class);
        if (pv != null) {
            String name = !pv.name().isEmpty() ? pv.name() : !pv.value().isEmpty() ? pv.value() : parameter.getParameterName();
            @SuppressWarnings("unchecked")
            Map<String, String> vars = (Map<String, String>) request.getAttribute(
                    HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
            raw = vars == null ? null : vars.get(name);
            required = pv.required();
        } else if (rp != null) {
            String name = !rp.name().isEmpty() ? rp.name() : !rp.value().isEmpty() ? rp.value() : parameter.getParameterName();
            raw = request.getParameter(name);
            required = rp.required() && org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE.equals(rp.defaultValue());
            if ((raw == null || raw.isBlank()) && !org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE.equals(rp.defaultValue())) {
                raw = rp.defaultValue();
            }
        } else {
            throw new IllegalStateException("@IdOf needs @PathVariable or @RequestParam: " + parameter);
        }
        if (raw == null || raw.isBlank()) {
            if (required || parameter.getParameterType().isPrimitive()) {
                throw new IllegalArgumentException("Missing id " + parameter.getParameterName());
            }
            return null;
        }
        IdRef ref = IdRef.parse(raw.trim());
        if (ref == null) throw new IllegalArgumentException("Not an id: " + parameter.getParameterName());
        long id;
        if (ref.isUuid()) {
            IdOf idOf = parameter.getParameterAnnotation(IdOf.class);
            id = publicIds.find(idOf.value(), ref.uuid())
                    .orElseThrow(() -> new PublicIdNotFoundException(idOf.value(), ref.uuid()));
        } else {
            id = ref.numeric();
        }
        Class<?> t = parameter.getParameterType();
        return (t == Integer.class || t == int.class) ? (Object) Math.toIntExact(id) : (Object) id;
    }

    /** Puts {@link IdOfArgumentResolver} ahead of the built-in resolvers. */
    @Configuration
    static class Registration {
        @Bean
        static BeanPostProcessor idOfArgumentResolverFirst(@Lazy PublicIds publicIds) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof RequestMappingHandlerAdapter adapter && adapter.getArgumentResolvers() != null) {
                        List<HandlerMethodArgumentResolver> all = new ArrayList<>();
                        all.add(new IdOfArgumentResolver(publicIds));
                        all.addAll(adapter.getArgumentResolvers());
                        adapter.setArgumentResolvers(all);
                    }
                    return bean;
                }
            };
        }
    }
}
