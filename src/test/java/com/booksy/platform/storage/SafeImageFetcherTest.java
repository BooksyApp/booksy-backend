package com.booksy.platform.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** SEC-25: the image migration must never be a way into our own network. */
class SafeImageFetcherTest {

    private static InetAddress ip(String s) throws java.net.UnknownHostException {
        return InetAddress.getByName(s);
    }

    @Test
    void privateAndSpecialAddressesAreNotPublic() throws Exception {
        for (String a : new String[] {"127.0.0.1", "10.1.2.3", "172.16.0.5", "192.168.1.1", "169.254.169.254",
                "0.0.0.0", "100.64.0.1", "224.0.0.1", "255.255.255.255", "::1", "fe80::1", "fd00::1",
                "::ffff:127.0.0.1", "::ffff:169.254.169.254"}) {
            assertThat(SafeImageFetcher.isPublic(ip(a))).as(a).isFalse();
        }
        assertThat(SafeImageFetcher.isPublic(ip("93.184.216.34"))).isTrue();
        assertThat(SafeImageFetcher.isPublic(ip("2a02:4780:41:ad8b::1"))).isTrue();
    }

    @Test
    void onlyHttpOnDefaultPortsWithoutCredentials() {
        for (String u : new String[] {"file:///etc/passwd", "gopher://x/", "ftp://x/a.jpg", "http://x:8080/a.jpg",
                "http://user:pw@x/a.jpg", "javascript:alert(1)", "", "http:///a.jpg"}) {
            assertThatThrownBy(() -> SafeImageFetcher.checkUrl(u)).as(u).isInstanceOf(SafeImageFetcher.Refused.class);
        }
    }

    @Test
    void aHostResolvingToTheMetadataAddressIsNeverRequested() throws Exception {
        HttpClient http = mock(HttpClient.class);
        SafeImageFetcher f = new SafeImageFetcher(http, host -> new InetAddress[] {ip("169.254.169.254")});
        assertThatThrownBy(() -> f.fetch("http://looks-public.example/a.jpg")).hasMessageContaining("address not allowed");
        verify(http, never()).send(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRedirectToAPrivateAddressIsRefused() throws Exception {
        HttpClient http = mock(HttpClient.class);
        HttpResponse<InputStream> redirect = mock(HttpResponse.class);
        when(redirect.statusCode()).thenReturn(302);
        when(redirect.headers()).thenReturn(HttpHeaders.of(Map.of("Location", List.of("http://internal.example/x")), (a, b) -> true));
        when(redirect.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn((HttpResponse) redirect);
        SafeImageFetcher f = new SafeImageFetcher(http, host -> host.startsWith("internal")
                ? new InetAddress[] {ip("10.0.0.7")} : new InetAddress[] {ip("93.184.216.34")});
        assertThatThrownBy(() -> f.fetch("https://public.example/a.jpg")).hasMessageContaining("address not allowed");
    }

    @Test
    @SuppressWarnings("unchecked")
    void somethingThatIsNotAnImageOrTooLargeIsRefused() throws Exception {
        HttpClient http = mock(HttpClient.class);
        HttpResponse<InputStream> html = mock(HttpResponse.class);
        when(html.statusCode()).thenReturn(200);
        when(html.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type", List.of("text/html")), (a, b) -> true));
        when(html.body()).thenReturn(new ByteArrayInputStream("<html>".getBytes()));
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn((HttpResponse) html);
        SafeImageFetcher f = new SafeImageFetcher(http, host -> new InetAddress[] {ip("93.184.216.34")});
        assertThatThrownBy(() -> f.fetch("https://public.example/a.jpg")).hasMessageContaining("not an image");

        HttpResponse<InputStream> big = mock(HttpResponse.class);
        when(big.statusCode()).thenReturn(200);
        when(big.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type", List.of("image/jpeg")), (a, b) -> true));
        when(big.body()).thenReturn(new ByteArrayInputStream(new byte[(int) ImageStorage.MAX_BYTES + 10]));
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn((HttpResponse) big);
        assertThatThrownBy(() -> f.fetch("https://public.example/a.jpg")).hasMessageContaining("too large");
    }
}
