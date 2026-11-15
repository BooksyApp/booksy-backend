package com.booksy.platform.storage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;

import org.springframework.stereotype.Component;

/**
 * SEC-25: downloads an image from a URL a salon once typed in, without letting that URL
 * reach anything inside our network. Only http(s) on the default ports; every address the
 * host resolves to must be public (no loopback, private, link-local — the cloud metadata
 * address — CGNAT, multicast or unspecified); redirects are not followed blindly but each
 * hop is checked again (at most 3); short timeouts; at most {@link ImageStorage#MAX_BYTES}
 * read; the response must say it is an image. What comes back is then re-encoded by
 * {@link ImageStorage}, so only pixels survive.
 *
 * Residual: the host is resolved here and again by the HTTP client, so a DNS answer that
 * changes between the two (rebinding) is not fully excluded. This runs only from an
 * admin-triggered one-off job, never on a user's request.
 */
@Component
public class SafeImageFetcher {

    public static final int MAX_REDIRECTS = 3;

    /** Thrown for anything that is not a safe, small image. The message is safe to log. */
    public static class Refused extends Exception {
        public Refused(String message) {
            super(message);
        }
    }

    /** Resolves a host name; replaceable in tests. */
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final HttpClient http;
    private final Resolver resolver;

    public SafeImageFetcher() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), InetAddress::getAllByName);
    }

    SafeImageFetcher(HttpClient http, Resolver resolver) {
        this.http = http;
        this.resolver = resolver;
    }

    public byte[] fetch(String url) throws Refused {
        URI uri = checkUrl(url);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            checkHost(uri.getHost());
            HttpResponse<InputStream> res;
            try {
                res = http.send(HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(10))
                        .header("User-Agent", "booqi-image-migration/1.0")
                        .header("Accept", "image/jpeg,image/png")
                        .GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                throw new Refused("download failed: " + e.getClass().getSimpleName());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Refused("interrupted");
            }
            int code = res.statusCode();
            if (code >= 300 && code < 400) {
                closeQuietly(res.body());
                String location = res.headers().firstValue("Location").orElseThrow(() -> new Refused("redirect without Location"));
                uri = checkUrl(uri.resolve(location).toString());
                continue;
            }
            if (code != 200) {
                closeQuietly(res.body());
                throw new Refused("HTTP " + code);
            }
            String type = res.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
            if (!type.startsWith("image/")) {
                closeQuietly(res.body());
                throw new Refused("not an image (" + type + ")");
            }
            long declared = res.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (declared > ImageStorage.MAX_BYTES) {
                closeQuietly(res.body());
                throw new Refused("too large");
            }
            return readCapped(res.body());
        }
        throw new Refused("too many redirects");
    }

    static URI checkUrl(String url) throws Refused {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.trim());
        } catch (IllegalArgumentException e) {
            throw new Refused("malformed URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) throw new Refused("scheme not allowed");
        if (uri.getHost() == null || uri.getHost().isBlank()) throw new Refused("no host");
        if (uri.getUserInfo() != null) throw new Refused("credentials in URL");
        int port = uri.getPort();
        if (port != -1 && port != 80 && port != 443) throw new Refused("port not allowed");
        return uri;
    }

    void checkHost(String host) throws Refused {
        InetAddress[] all;
        try {
            all = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw new Refused("unknown host");
        }
        if (all == null || all.length == 0) throw new Refused("unknown host");
        for (InetAddress a : all) {
            if (!isPublic(a)) throw new Refused("address not allowed");
        }
    }

    /** False for every address that must never be fetched from the server. */
    public static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int b0 = b[0] & 0xff, b1 = b[1] & 0xff;
            if (b0 == 0) return false;                                // 0.0.0.0/8
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return false;     // 100.64/10 CGNAT
            if (b0 == 192 && b1 == 0 && (b[2] & 0xff) == 0) return false; // 192.0.0/24
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false;    // benchmarking
            if (b0 >= 240) return false;                              // reserved + broadcast
            return true;
        }
        if (a instanceof Inet6Address) {
            if ((b[0] & 0xfe) == 0xfc) return false;                  // fc00::/7 unique local
            boolean mapped = true;                                    // ::ffff:a.b.c.d
            for (int i = 0; i < 10; i++) mapped &= b[i] == 0;
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                try {
                    return isPublic(InetAddress.getByAddress(new byte[] {b[12], b[13], b[14], b[15]}));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
            if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x01 && b[2] == 0x0d && (b[3] & 0xff) == 0xb8) return false; // doc
            return true;
        }
        return false;
    }

    private static byte[] readCapped(InputStream in) throws Refused {
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > ImageStorage.MAX_BYTES) throw new Refused("too large");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new Refused("download failed: " + e.getClass().getSimpleName());
        }
    }

    private static void closeQuietly(InputStream in) {
        try {
            if (in != null) in.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }
}
