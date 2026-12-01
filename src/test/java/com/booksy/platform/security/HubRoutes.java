package com.booksy.platform.security;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * PERMS-2026-12: every controller route a salon-panel (hub) token can call — not public, not
 * the back office, not the customer-scoped prefixes, and allowed for the hub by AppAudience.
 */
final class HubRoutes {

    private HubRoutes() {}

    /** method, template ("/api/bookings/{id}"), sample path ("/api/bookings/1"), handler. */
    record Route(String method, String template, String path, String handler) {
        String key() { return method + " " + template; }
    }

    static List<Route> all() {
        try {
            YamlPropertiesFactoryBean y = new YamlPropertiesFactoryBean();
            y.setResources(new ClassPathResource("application.yml"));
            String[] exempt = y.getObject().getProperty("tenant.exempt-prefixes").split(",");
            var scan = new ClassPathScanningCandidateComponentProvider(false);
            scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
            scan.addIncludeFilter(new AnnotationTypeFilter(org.springframework.stereotype.Controller.class));
            List<Route> out = new ArrayList<>();
            for (BeanDefinition bd : scan.findCandidateComponents("com.booksy")) {
                Class<?> type = Class.forName(bd.getBeanClassName());
                var src = type.getProtectionDomain().getCodeSource();
                if (src != null && src.getLocation() != null && src.getLocation().getPath().contains("test-classes")) continue;
                RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
                String[] bases = base == null || base.path().length == 0 ? new String[] {""} : base.path();
                for (Method m : type.getDeclaredMethods()) {
                    RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                    if (rm == null) continue;
                    String[] paths = rm.path().length == 0 ? new String[] {""} : rm.path();
                    RequestMethod[] verbs = rm.method().length == 0 ? new RequestMethod[] {RequestMethod.GET} : rm.method();
                    for (String b : bases) for (String p : paths) for (RequestMethod v : verbs) {
                        String template = b + p;
                        String path = template.replaceAll("\\{[^}]+}", "1");
                        if (!hubCallable(v.name(), path, exempt)) continue;
                        out.add(new Route(v.name(), template, path, type.getSimpleName() + "." + m.getName()));
                    }
                }
            }
            return out;
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean hubCallable(String verb, String path, String[] exempt) {
        if (PublicRoutes.isPublic(verb, path)) return false;
        if (path.startsWith("/api/admin") || path.startsWith("/actuator") || path.startsWith("/api/v1/ext")) return false;
        for (String e : exempt) if (!e.isBlank() && path.startsWith(e.trim())) return false;
        return AppAudience.allowedFor(verb, path).contains(AppAudience.HUB);
    }
}
