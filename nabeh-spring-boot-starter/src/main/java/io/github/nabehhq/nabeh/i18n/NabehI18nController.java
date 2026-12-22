package io.github.nabehhq.nabeh.i18n;

import java.time.Duration;
import java.util.Optional;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.properties.NabehProperties;

/**
 * Serves the enabled locale registry and pre-computed merged ICU message catalogs.
 */
@RestController
@RequestMapping("${nabeh.web.path:/nabeh}/api/i18n")
public class NabehI18nController {

    private final LocaleRegistry localeRegistry;
    private final MessageCatalog messageCatalog;
    private final CacheControl cacheControl;

    public NabehI18nController(LocaleRegistry localeRegistry, MessageCatalog messageCatalog,
            NabehProperties properties) {
        this.localeRegistry = localeRegistry;
        this.messageCatalog = messageCatalog;
        Duration ttl = properties.getI18n().getCacheTtl();
        this.cacheControl = (ttl == null || ttl.isZero() || ttl.isNegative()) ? CacheControl.noCache().cachePrivate()
                : CacheControl.maxAge(ttl).cachePrivate();
    }

    @GetMapping(path = "/locales", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> locales(
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        return respond(messageCatalog.localesPayload(), ifNoneMatch);
    }

    @GetMapping(path = "/messages/{tag}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> messages(@PathVariable("tag") String tag,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        // Strict in-memory lookup prevents path traversal and hides disabled/unknown tags.
        String enabledTag = localeRegistry.normalizeEnabledTag(tag);
        if (enabledTag == null) {
            return ResponseEntity.notFound().build();
        }
        Optional<MessageCatalog.PrecomputedPayload> payload = messageCatalog.messagesPayload(enabledTag);
        return payload.map(p -> respond(p, ifNoneMatch)).orElseGet(() -> ResponseEntity.notFound().build());
    }

    private ResponseEntity<byte[]> respond(MessageCatalog.PrecomputedPayload payload, String ifNoneMatch) {
        if (matchesETag(ifNoneMatch, payload.eTag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(payload.eTag()).cacheControl(cacheControl)
                    .build();
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).eTag(payload.eTag())
                .cacheControl(cacheControl).body(payload.jsonBytes());
    }

    private static boolean matchesETag(String header, String eTag) {
        if (header == null || header.isBlank()) {
            return false;
        }
        for (String candidate : header.split(",")) {
            String trimmed = candidate.trim();
            if ("*".equals(trimmed) || eTag.equals(trimmed)) {
                return true;
            }
        }
        return false;
    }
}
