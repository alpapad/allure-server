package io.qameta.allure.golden;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compares the folders {@code data} and {@code widgets} of two Allure reports that were made from the same
 * results.
 *
 * <p>The generator gives each test case and each attachment a random uid, and it writes the uid in the file
 * names and in the JSON. This class replaces each random uid by a key that comes from the content, and it
 * sorts the JSON arrays whose order depends on the uid. A file without a random uid must be equal byte for
 * byte. The class normalizes only the files that are not equal byte for byte, and it lists them.
 *
 * <p>Random values that the comparison handles:
 * <ul>
 *   <li>{@code uid} of a test case, and the file name {@code data/test-cases/<uid>.json}: the key is
 *   {@code tc:<fullName>#<historyId>@<start>};</li>
 *   <li>{@code uid} and {@code source} of an attachment, and the file name in {@code data/attachments}:
 *   the key is {@code att:<key of the test case>|<position>|<name>};</li>
 *   <li>file name of a container ({@code <uid>-container.json}): the key is {@code ct:} with the sorted keys
 *   of its {@code children};</li>
 *   <li>the order of the rows of a CSV file and of the elements of a JSON array of test cases: the order
 *   follows the random uid;</li>
 *   <li>the order of all arrays of {@code data/timeline.json}.</li>
 * </ul>
 *
 * <p>Fields that the generator writes at generation time: none in {@code data} and {@code widgets}
 * (measured with two runs of upstream 2.39.0 on the golden results). The only such value, {@code reportUuid},
 * is in {@code index.html}, which this class does not compare.
 */
final class GoldenReportNormalizer {

    /** The report folders that are compared. */
    static final List<String> COMPARED_FOLDERS = List.of("data", "widgets");

    /** Fields that differ at each run and that are ignored in the JSON. Measured: none. */
    static final List<String> IGNORED_FIELDS = List.of();

    /**
     * JSON files whose arrays have no stable order: the generator sorts the groups of the timeline by a
     * hash that changes at each run (measured with two runs of upstream 2.39.0). All arrays of these files
     * are sorted before the compare.
     */
    static final List<String> UNORDERED_FILES = List.of("data/timeline.json");

    private static final String TEST_CASES = "data/test-cases/";
    private static final String ATTACHMENTS = "data/attachments/";
    private static final String CONTAINER_SUFFIX = "-container.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Result of a comparison.
     *
     * @param differences     the differences, empty when the reports are the same
     * @param normalizedFiles the files that were not equal byte for byte and that needed normalization
     */
    record Result(List<String> differences, List<String> normalizedFiles) {

        boolean same() {
            return differences.isEmpty();
        }

        String describe() {
            return "Differences: " + differences + System.lineSeparator()
                + "Files that needed normalization (random uids, order): " + normalizedFiles + System.lineSeparator()
                + "Files with unordered arrays: " + UNORDERED_FILES + System.lineSeparator()
                + "Ignored JSON fields: " + IGNORED_FIELDS;
        }
    }

    Result compare(Path expectedReport, Path actualReport) throws IOException {
        final List<String> differences = new ArrayList<>();
        final List<String> normalized = new ArrayList<>();
        final Side expected = new Side("upstream", expectedReport, differences);
        final Side actual = new Side("fork", actualReport, differences);

        for (String path : expected.files.keySet()) {
            if (!actual.files.containsKey(path)) {
                differences.add("only in upstream: " + path);
            }
        }
        for (String path : actual.files.keySet()) {
            if (!expected.files.containsKey(path)) {
                differences.add("only in fork: " + path);
            }
        }
        for (Map.Entry<String, Path> entry : expected.files.entrySet()) {
            final Path other = actual.files.get(entry.getKey());
            if (other == null) {
                continue;
            }
            final byte[] left = Files.readAllBytes(entry.getValue());
            final byte[] right = Files.readAllBytes(other);
            if (Arrays.equals(left, right)) {
                continue;
            }
            normalized.add(entry.getKey());
            compareNormalized(entry.getKey(), left, right, expected, actual, differences);
        }
        return new Result(List.copyOf(differences), List.copyOf(normalized));
    }

    private static void compareNormalized(String path, byte[] left, byte[] right, Side expected, Side actual,
                                          List<String> differences) throws IOException {
        if (path.endsWith(".json") && !path.startsWith(ATTACHMENTS)) {
            final boolean unordered = UNORDERED_FILES.contains(path);
            final JsonNode a = normalize(MAPPER.readTree(left), expected, unordered);
            final JsonNode b = normalize(MAPPER.readTree(right), actual, unordered);
            if (!a.equals(b)) {
                differences.add(path + " differs after normalization at " + firstDifference(a, b, ""));
            }
        } else if (path.endsWith(".csv")) {
            if (!sortedLines(left).equals(sortedLines(right))) {
                differences.add(path + " differs after sorting the rows");
            }
        } else {
            differences.add(path + " differs (not normalized: not a JSON or CSV file)");
        }
    }

    private static List<String> sortedLines(byte[] content) {
        return new String(content, StandardCharsets.UTF_8).lines().sorted().collect(Collectors.toList());
    }

    private static JsonNode normalize(JsonNode node, Side side, boolean unordered) {
        final JsonNode mapped = replaceUids(node, side);
        sortArrays(mapped, unordered);
        removeIgnored(mapped);
        return mapped;
    }

    private static JsonNode replaceUids(JsonNode node, Side side) {
        if (node.isTextual()) {
            return JsonNodeFactory.instance.textNode(side.map(node.asText()));
        }
        if (node.isObject()) {
            final ObjectNode result = JsonNodeFactory.instance.objectNode();
            node.fields().forEachRemaining(field -> result.set(field.getKey(), replaceUids(field.getValue(), side)));
            return result;
        }
        if (node.isArray()) {
            final ArrayNode result = JsonNodeFactory.instance.arrayNode();
            node.forEach(element -> result.add(replaceUids(element, side)));
            return result;
        }
        return node;
    }

    /** Sorts an array when each element is an object with the uid of a test case: its order follows the uid. */
    private static void sortArrays(JsonNode node, boolean unordered) {
        node.forEach(child -> sortArrays(child, unordered));
        if (!node.isArray() || node.size() < 2 || !(unordered || allTestCaseObjects(node))) {
            return;
        }
        final List<JsonNode> elements = new ArrayList<>();
        node.forEach(elements::add);
        elements.sort(Comparator.comparing((JsonNode element) -> element.path("uid").asText())
            .thenComparing(JsonNode::toString));
        ((ArrayNode) node).removeAll();
        elements.forEach(((ArrayNode) node)::add);
    }

    private static boolean allTestCaseObjects(JsonNode array) {
        for (JsonNode element : array) {
            if (!element.isObject() || !element.path("uid").isTextual()
                || !element.get("uid").asText().startsWith("tc:")) {
                return false;
            }
        }
        return true;
    }

    private static void removeIgnored(JsonNode node) {
        if (node.isObject()) {
            ((ObjectNode) node).remove(IGNORED_FIELDS);
        }
        node.forEach(GoldenReportNormalizer::removeIgnored);
    }

    private static String firstDifference(JsonNode a, JsonNode b, String pointer) {
        if (a.getNodeType() != b.getNodeType()) {
            return pointer + " (type)";
        }
        if (a.isObject()) {
            final List<String> names = new ArrayList<>();
            a.fieldNames().forEachRemaining(names::add);
            b.fieldNames().forEachRemaining(name -> {
                if (!names.contains(name)) {
                    names.add(name);
                }
            });
            for (String name : names) {
                if (!a.has(name) || !b.has(name)) {
                    return pointer + "/" + name + " (missing)";
                }
                if (!a.get(name).equals(b.get(name))) {
                    return firstDifference(a.get(name), b.get(name), pointer + "/" + name);
                }
            }
        }
        if (a.isArray()) {
            if (a.size() != b.size()) {
                return pointer + " (size " + a.size() + " and " + b.size() + ")";
            }
            for (int i = 0; i < a.size(); i++) {
                if (!a.get(i).equals(b.get(i))) {
                    return firstDifference(a.get(i), b.get(i), pointer + "/" + i);
                }
            }
        }
        return pointer + " (" + a + " and " + b + ")";
    }

    /** The files of one report, with the random uids mapped to keys. */
    private static final class Side {

        private final Map<String, String> keys = new HashMap<>();
        private final Map<String, Path> files = new TreeMap<>();
        private final Map<String, Path> rawFiles = new TreeMap<>();

        Side(String name, Path root, List<String> problems) throws IOException {
            for (String folder : COMPARED_FOLDERS) {
                final Path start = root.resolve(folder);
                if (!Files.isDirectory(start)) {
                    problems.add(name + " has no folder " + folder);
                    continue;
                }
                try (Stream<Path> stream = Files.walk(start)) {
                    for (Path file : (Iterable<Path>) stream.filter(Files::isRegularFile)::iterator) {
                        rawFiles.put(root.relativize(file).toString().replace('\\', '/'), file);
                    }
                }
            }
            readTestCaseKeys(problems, name);
            readContainerKeys();
            for (Map.Entry<String, Path> entry : rawFiles.entrySet()) {
                final String path = entry.getKey();
                final int slash = path.lastIndexOf('/');
                final String mapped = path.substring(0, slash + 1) + mapFileName(path.substring(slash + 1));
                if (files.put(mapped, entry.getValue()) != null) {
                    problems.add(name + " has two files for the key " + mapped);
                }
            }
        }

        private void readTestCaseKeys(List<String> problems, String name) throws IOException {
            for (Map.Entry<String, Path> entry : rawFiles.entrySet()) {
                if (!entry.getKey().startsWith(TEST_CASES) || !entry.getKey().endsWith(".json")) {
                    continue;
                }
                final JsonNode testCase = MAPPER.readTree(entry.getValue().toFile());
                final String key = "tc:" + testCase.path("fullName").asText() + "#"
                    + testCase.path("historyId").asText() + "@" + testCase.path("time").path("start").asText();
                if (keys.put(testCase.path("uid").asText(), key) != null) {
                    problems.add(name + " has two test cases with the same uid " + testCase.path("uid").asText());
                }
                collectAttachmentKeys(testCase, key, new int[] {0}, true);
            }
        }

        private void collectAttachmentKeys(JsonNode node, String testCaseKey, int[] position, boolean top) {
            if (!top && node.isObject() && node.path("uid").isTextual() && node.path("source").isTextual()
                && node.path("name").isTextual()) {
                keys.put(node.get("uid").asText(),
                    "att:" + testCaseKey + "|" + position[0]++ + "|" + node.get("name").asText());
            }
            node.forEach(child -> collectAttachmentKeys(child, testCaseKey, position, false));
        }

        private void readContainerKeys() throws IOException {
            for (Map.Entry<String, Path> entry : rawFiles.entrySet()) {
                final String file = entry.getKey().substring(entry.getKey().lastIndexOf('/') + 1);
                if (!entry.getKey().startsWith("data/") || !file.endsWith(CONTAINER_SUFFIX)) {
                    continue;
                }
                final JsonNode container = MAPPER.readTree(entry.getValue().toFile());
                final List<String> children = new ArrayList<>();
                container.path("children").forEach(child -> children.add(map(child.asText())));
                children.sort(Comparator.naturalOrder());
                keys.put(file.substring(0, file.length() - CONTAINER_SUFFIX.length()),
                    "ct:" + String.join(",", children));
            }
        }

        private String mapFileName(String file) {
            if (file.endsWith(CONTAINER_SUFFIX)) {
                final String key = keys.get(file.substring(0, file.length() - CONTAINER_SUFFIX.length()));
                return key == null ? file : key + CONTAINER_SUFFIX;
            }
            return map(file);
        }

        /** Maps a uid, or a name that is a uid with an extension, to its key. Other values stay as they are. */
        String map(String value) {
            final String direct = keys.get(value);
            if (direct != null) {
                return direct;
            }
            final int dot = value.lastIndexOf('.');
            if (dot > 0) {
                final String key = keys.get(value.substring(0, dot));
                if (key != null) {
                    return key + value.substring(dot);
                }
            }
            return value;
        }
    }
}
