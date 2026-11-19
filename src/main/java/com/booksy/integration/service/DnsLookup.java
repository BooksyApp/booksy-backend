package com.booksy.integration.service;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;

import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.InitialDirContext;

import org.springframework.stereotype.Component;

/** The two DNS questions the domain check asks. An interface so tests answer without the network. */
public interface DnsLookup {

    /** CNAME targets of the name (lower-case, no trailing dot); empty when it has none. */
    List<String> cnames(String name);

    /** Addresses the name resolves to (after following any CNAME); empty when it does not resolve. */
    List<String> addresses(String name);

    @Component
    class System implements DnsLookup {

        @Override
        public List<String> cnames(String name) {
            List<String> out = new ArrayList<>();
            Hashtable<String, String> env = new Hashtable<>();
            env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
            env.put("java.naming.provider.url", "dns:");
            env.put("com.sun.jndi.dns.timeout.initial", "2000");
            env.put("com.sun.jndi.dns.timeout.retries", "2");
            try {
                Attributes attrs = new InitialDirContext(env).getAttributes(name, new String[] {"CNAME"});
                Attribute a = attrs.get("CNAME");
                if (a != null) {
                    for (int i = 0; i < a.size(); i++) out.add(strip(String.valueOf(a.get(i))));
                }
            } catch (NamingException e) {
                // no such name or no CNAME: the same answer, an empty list
            }
            return out;
        }

        @Override
        public List<String> addresses(String name) {
            List<String> out = new ArrayList<>();
            try {
                for (InetAddress a : InetAddress.getAllByName(name)) out.add(a.getHostAddress());
            } catch (java.net.UnknownHostException e) {
                // does not resolve
            }
            return out;
        }

        static String strip(String host) {
            String h = host.trim().toLowerCase(Locale.ROOT);
            return h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
        }
    }
}
