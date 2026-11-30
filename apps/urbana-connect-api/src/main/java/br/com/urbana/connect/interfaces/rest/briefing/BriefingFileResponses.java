package br.com.urbana.connect.interfaces.rest.briefing;

import br.com.urbana.connect.application.briefing.BriefingDraftService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

final class BriefingFileResponses {
    private BriefingFileResponses() {
    }

    static ResponseEntity<byte[]> privateFile(BriefingDraftService.StoredFile file) {
        return ResponseEntity.ok()
                .contentType(MediaTypeParser.parse(file.contentType()))
                .contentLength(file.bytes().length)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header("X-Content-Type-Options", "nosniff")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Robots-Tag", "noindex")
                .body(file.bytes());
    }

    private static final class MediaTypeParser {
        private MediaTypeParser() {
        }

        static org.springframework.http.MediaType parse(String value) {
            try {
                return org.springframework.http.MediaType.parseMediaType(value);
            } catch (RuntimeException invalid) {
                return org.springframework.http.MediaType.APPLICATION_OCTET_STREAM;
            }
        }
    }
}
