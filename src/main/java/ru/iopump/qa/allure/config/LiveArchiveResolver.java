package ru.iopump.qa.allure.config;

import io.qameta.allure.ReportGenerationException;
import io.qameta.allure.output.ReportOutput;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.core.io.Resource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.resource.ResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;
import org.springframework.web.util.UriUtils;
import ru.iopump.qa.allure.service.LiveAttachments;
import ru.iopump.qa.allure.service.LiveVersionStore;
import ru.iopump.qa.allure.service.PathUtil;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps a request path {@code <uuid>/v<n>/<entry>} to one entry of a live version zip. It follows the rules of
 * {@link ReportArchiveResolver}: the path is decoded once and then tested, an empty entry (the path ends with a slash) means {@code index.html}, the path without the slash gives nothing,
 * any other entry name must pass {@link ReportOutput#checkName(String)}, the name is only a key in the zip, and the
 * resolver never calls the rest of the chain. The version is {@code v} and 1 to 9 digits.
 *
 * <p>An entry {@code data/attachments/<source>} that is not in the zip is looked up in the run storage through
 * {@link LiveAttachments} (incremental mode).
 *
 * <p>The resolver sets the {@code Cache-Control} header itself: {@code max-age=3600, private} for a normal response
 * and {@code no-cache} for a fallback response (served from a newer version than the request names).
 *
 * <p>Thread safety: the class has no state.
 */
public final class LiveArchiveResolver implements ResourceResolver {

    private static final Pattern PATH = Pattern.compile(
        "(" + PathUtil.UUID_PATTERN + ")/v([0-9]{1,9})(?:/(.*))?", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final String ATTACHMENTS_PREFIX = "data/attachments/";
    private static final String TEST_CASES_PREFIX = "data/test-cases/";

    private final ObjectProvider<LiveVersionStore> store;
    private final ObjectProvider<LiveAttachments> attachments;

    public LiveArchiveResolver(ObjectProvider<LiveVersionStore> store, ObjectProvider<LiveAttachments> attachments) {
        this.store = store;
        this.attachments = attachments;
    }

    @Override
    public Resource resolveResource(HttpServletRequest request,
                                    String requestPath,
                                    List<? extends Resource> locations,
                                    ResourceResolverChain chain) {
        final String path = requestPath.startsWith("/") ? requestPath.substring(1) : requestPath;
        final String decoded;
        try {
            decoded = UriUtils.decode(path, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        final Matcher matcher = PATH.matcher(decoded);
        if (!matcher.matches()) {
            return null;
        }
        final UUID uuid = UUID.fromString(matcher.group(1).toLowerCase(Locale.ROOT));
        final int version = Integer.parseInt(matcher.group(2));
        // The handler can remove the trailing slash from the path. The request URI shows the real form. The form
        // without the trailing slash is not served: a redirect makes the slash (relative assets need it).
        String rest = matcher.group(3);
        if (rest == null) {
            if (!request.getRequestURI().endsWith("/")) {
                return null;
            }
            rest = "";
        }
        if (rest.isEmpty()) {
            rest = "index.html";
        } else {
            try {
                ReportOutput.checkName(rest);
            } catch (ReportGenerationException e) {
                return null;
            }
        }
        final LiveVersionStore versions = store.getObject();
        final boolean data = rest.startsWith(ATTACHMENTS_PREFIX) || rest.startsWith(TEST_CASES_PREFIX);
        int used = version;
        boolean fallback = false;
        if (data && !Files.isRegularFile(versions.zipPath(uuid, version))) {
            // The version was deleted (a viewer stays on an old version). Live renders use stable names, so the
            // newest version has the same test cases and attachments. Other paths of a missing version give nothing.
            final OptionalInt newest = versions.latest(uuid, Integer.MAX_VALUE);
            if (newest.isEmpty()) {
                return null;
            }
            used = newest.getAsInt();
            fallback = true;
        }
        Resource resource = open(versions, uuid, used, rest);
        if (resource == null && data && !fallback && !Files.isRegularFile(versions.zipPath(uuid, version))) {
            // The version was deleted after the check above (a race with the delete of old versions). Run the
            // fallback once. A deletion between open() and getInputStream() of a resource that is already open
            // is accepted: that one request fails and the viewer loads the file again (the next request uses the
            // fallback).
            final OptionalInt newest = versions.latest(uuid, Integer.MAX_VALUE);
            if (newest.isPresent()) {
                fallback = true;
                resource = open(versions, uuid, newest.getAsInt(), rest);
            }
        }
        if (resource != null) {
            setCacheControl(fallback);
        }
        return resource;
    }

    private Resource open(LiveVersionStore versions, UUID uuid, int used, String rest) {
        final Resource entry = versions.openEntry(uuid, used, rest).orElse(null);
        if (entry != null || !rest.startsWith(ATTACHMENTS_PREFIX)) {
            return entry;
        }
        // Incremental mode: the version zip has no attachment. The map of the version used names the run file.
        return attachments.getObject().open(uuid, used, rest).orElse(null);
    }

    /**
     * A normal response of a numbered version never changes, so it can be cached for some time. A fallback response
     * comes from a newer version than the request names, so a cache must ask again.
     */
    private static void setCacheControl(boolean fallback) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
            && attributes.getResponse() != null) {
            attributes.getResponse().setHeader(HttpHeaders.CACHE_CONTROL,
                fallback ? CacheControl.noCache().getHeaderValue()
                    : CacheControl.maxAge(1, TimeUnit.HOURS).cachePrivate().getHeaderValue());
        }
    }

    @Override
    public String resolveUrlPath(String resourcePath, List<? extends Resource> locations, ResourceResolverChain chain) {
        return null;
    }
}
