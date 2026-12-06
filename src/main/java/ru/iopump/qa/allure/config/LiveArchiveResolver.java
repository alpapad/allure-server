package ru.iopump.qa.allure.config;

import io.qameta.allure.ReportGenerationException;
import io.qameta.allure.output.ReportOutput;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.resource.ResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;
import org.springframework.web.util.UriUtils;
import ru.iopump.qa.allure.service.LiveVersionStore;
import ru.iopump.qa.allure.service.PathUtil;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps a request path {@code <uuid>/v<n>/<entry>} to one entry of a live version zip. It follows the rules of
 * {@link ReportArchiveResolver}: the path is decoded once and then tested, an empty entry (the path ends with a slash) means {@code index.html}, the path without the slash gives nothing,
 * any other entry name must pass {@link ReportOutput#checkName(String)}, the name is only a key in the zip, and the
 * resolver never calls the rest of the chain. The version is {@code v} and 1 to 9 digits.
 *
 * <p>Thread safety: the class has no state.
 */
public final class LiveArchiveResolver implements ResourceResolver {

    private static final Pattern PATH = Pattern.compile(
        "(" + PathUtil.UUID_PATTERN + ")/v([0-9]{1,9})(?:/(.*))?", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final ObjectProvider<LiveVersionStore> store;

    public LiveArchiveResolver(ObjectProvider<LiveVersionStore> store) {
        this.store = store;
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
        return store.getObject().openEntry(uuid, version, rest).orElse(null);
    }

    @Override
    public String resolveUrlPath(String resourcePath, List<? extends Resource> locations, ResourceResolverChain chain) {
        return null;
    }
}
