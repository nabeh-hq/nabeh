package io.github.nabehhq.nabeh.server.filter;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Logs every HTTP request to the console with method, path, status code and elapsed time. Skips actuator (including
 * health checks) and static-asset paths so those requests do not fill the log or the OTLP log export.
 */
@Component
public class NabehRequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(NabehRequestLoggingFilter.class);

    private static final Set<String> STATIC_EXTENSIONS = Set.of("js", "css", "map", "html", "ico", "png", "jpg", "jpeg",
            "gif", "svg", "webp", "woff", "woff2", "ttf", "eot");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            String method = request.getMethod();
            String path = request.getRequestURI();
            int status = response.getStatus();
            log.info("{} {} {} {}ms", method, path, status, elapsed);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return skip(request.getRequestURI());
    }

    public static boolean skip(String path) {
        if (path == null || path.isEmpty()) {
            return true;
        }
        int separator = path.indexOf(';');
        String normalized = separator < 0 ? path : path.substring(0, separator);
        return actuator(normalized) || staticAsset(normalized);
    }

    private static boolean actuator(String path) {
        int at = path.indexOf("/actuator");
        if (at < 0) {
            return false;
        }
        int end = at + "/actuator".length();
        return end == path.length() || path.charAt(end) == '/';
    }

    private static boolean staticAsset(String path) {
        int slash = path.lastIndexOf('/');
        String file = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = file.lastIndexOf('.');
        if (dot < 0 || dot == file.length() - 1) {
            return false;
        }
        return STATIC_EXTENSIONS.contains(file.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
}
