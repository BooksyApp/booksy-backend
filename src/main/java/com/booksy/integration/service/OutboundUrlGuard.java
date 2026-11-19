package com.booksy.integration.service;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.function.Function;

/**
 * FG-W5-11: SSRF guard for webhook URLs. The server calls a URL an owner typed in, so the URL must
 * be https, must name a host (no user:password@), and every address that host resolves to must be a
 * public one: no loopback, private (RFC 1918, unique-local), link-local (including the cloud metadata
 * address 169.254.169.254), carrier-grade NAT, multicast, "this network" or reserved range.
 *
 * It runs when the endpoint is saved and again right before every delivery (a name can be re-pointed
 * after it was approved). Redirects are never followed by the sender.
 */
public final class OutboundUrlGuard {

    /** Why a URL is refused. The message is safe to show to the owner. */
    public static final class Blocked extends RuntimeException {
        public Blocked(String message) {
            super(message);
        }
    }

    private final Function<String, InetAddress[]> resolver;

    public OutboundUrlGuard() {
        this(host -> {
            try {
                return InetAddress.getAllByName(host);
            } catch (UnknownHostException e) {
                throw new Blocked("The host name does not resolve");
            }
        });
    }

    /** For tests: a resolver that does not touch DNS. */
    public OutboundUrlGuard(Function<String, InetAddress[]> resolver) {
        this.resolver = resolver;
    }

    /** Returns the parsed URI, or throws {@link Blocked}. */
    public URI check(String url) {
        if (url == null || url.isBlank() || url.length() > 500) throw new Blocked("Enter a URL (max 500 characters)");
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (java.net.URISyntaxException e) {
            throw new Blocked("The URL is not valid");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) throw new Blocked("Only https:// URLs are allowed");
        if (uri.getUserInfo() != null) throw new Blocked("A URL with a user name or password is not allowed");
        String host = uri.getHost();
        if (host == null || host.isBlank()) throw new Blocked("The URL has no host");
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) throw new Blocked("The port is not valid");
        String h = host.toLowerCase(Locale.ROOT);
        if (h.equals("localhost") || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")) {
            throw new Blocked("This host is not allowed");
        }
        InetAddress[] addresses = resolver.apply(host.startsWith("[") ? host.substring(1, host.length() - 1) : host);
        if (addresses == null || addresses.length == 0) throw new Blocked("The host name does not resolve");
        for (InetAddress a : addresses) {
            if (!isPublic(a)) throw new Blocked("This address is not allowed: private, local or reserved networks are blocked");
        }
        return uri;
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) return publicV4(b);
        if (a instanceof Inet6Address) {
            // ::ffff:a.b.c.d (IPv4-mapped) and ::a.b.c.d (IPv4-compatible): judge the IPv4 inside.
            boolean zeros = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) zeros = false;
            if (zeros && ((b[10] == (byte) 0xff && b[11] == (byte) 0xff) || (b[10] == 0 && b[11] == 0))) {
                return publicV4(new byte[] {b[12], b[13], b[14], b[15]});
            }
            int first = b[0] & 0xff;
            if ((first & 0xfe) == 0xfc) return false;                       // fc00::/7 unique local
            if (first == 0x20 && (b[1] & 0xff) == 0x01 && b[2] == 0x0d && (b[3] & 0xff) == 0xb8) return false; // 2001:db8::/32 docs
            if (first == 0x20 && b[1] == 0x02) return publicV4(new byte[] {b[2], b[3], b[4], b[5]});            // 6to4
            if (first == 0x00 || first == 0xff) return false;
            return true;
        }
        return false;
    }

    private static boolean publicV4(byte[] b) {
        int a = b[0] & 0xff, c = b[1] & 0xff;
        if (a == 0 || a == 10 || a == 127) return false;
        if (a == 100 && c >= 64 && c <= 127) return false;                  // 100.64/10 carrier-grade NAT
        if (a == 169 && c == 254) return false;                             // link-local, cloud metadata
        if (a == 172 && c >= 16 && c <= 31) return false;
        if (a == 192 && c == 168) return false;
        if (a == 192 && c == 0 && (b[2] & 0xff) == 0) return false;         // 192.0.0.0/24
        if (a == 192 && c == 0 && (b[2] & 0xff) == 2) return false;         // TEST-NET-1
        if (a == 198 && (c == 18 || c == 19)) return false;                 // benchmarking
        if (a == 198 && c == 51 && (b[2] & 0xff) == 100) return false;      // TEST-NET-2
        if (a == 203 && c == 0 && (b[2] & 0xff) == 113) return false;       // TEST-NET-3
        return a < 224;                                                      // multicast and 240/4 reserved
    }
}
