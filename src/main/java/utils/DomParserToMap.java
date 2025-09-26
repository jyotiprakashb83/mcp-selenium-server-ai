package utils;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;
import java.io.FileWriter;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;


public class DomParserToMap {
    private static final String OUTPUT_FILE = "xpath_mapping.txt";

    private static final String INPUT_URL = "https://webscraper.io/test-sites/e-commerce/allinone"; // Replace with your URL
    private static final String OLLAMA_URL = "http://localhost:11434/api/generate"; // Local Ollama endpoint

    public static void main(String[] args) {
        try {
            // Fetch HTML from URL
            Document doc = Jsoup.connect(INPUT_URL).get();
            String pageName = "sample_page";

            // Clean HTML
            doc = cleanDom(doc);

            // Map to store page -> element -> xpath
            Map<String, Map<String, String>> xpathMap = new HashMap<>();
            Map<String, String> elementMap = new HashMap<>();

            // Select all elements
            Elements elements = doc.select("*");
            for (Element element : elements) {
                String tagName = element.tagName();
                if (!tagName.equals("html") && !tagName.equals("body") && !tagName.equals("head")) {
                    String elementName = getElementName(element);
                    String xpath = generateDynamicXPath(element);
                    elementMap.put(elementName, xpath);
                }
            }

            xpathMap.put(pageName, elementMap);

            // Write to file
            writeToFile(xpathMap);

            // Send map to Ollama
            sendToOllama(xpathMap);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static String getElementName(Element element) {
        // Prioritize naming: id, name, aria-label, class, tag with context
        if (!element.id().isEmpty()) {
            return element.id();
        }
        if (element.hasAttr("name") && !element.attr("name").isEmpty()) {
            return element.attr("name");
        }
        if (element.hasAttr("aria-label") && !element.attr("aria-label").isEmpty()) {
            return element.attr("aria-label").replaceAll("[^a-zA-Z0-9_]", "_").toLowerCase();
        }
        if (!element.className().isEmpty()) {
            return element.className().split(" ")[0].replaceAll("[^a-zA-Z0-9_]", "_").toLowerCase();
        }
        // Fallback: tag name with parent context
        String tagName = element.tagName();
        Element parent = element.parent();
        String prefix = parent != null && !parent.tagName().equals("body") && !parent.tagName().equals("html")
                ? parent.tagName() + "_" : "";
        return prefix + tagName;
    }

    private static Document cleanDom(Document doc) {
        // Remove script tags
        doc.select("script").remove();
        // Remove style tags
        doc.select("style").remove();
        // Remove comments
        doc.select("*").forEach(element -> {
            element.childNodes().stream()
                    .filter(node -> node instanceof TextNode && node.toString().trim().startsWith("<!--"))
                    .forEach(Node::remove);
        });
        // Remove empty elements (except html, body, head)
        doc.select("*").stream()
                .filter(element -> !element.tagName().equals("html") && !element.tagName().equals("body") && !element.tagName().equals("head"))
                .filter(element -> element.ownText().isEmpty() && element.children().isEmpty())
                .forEach(Element::remove);
        return doc;
    }

    private static String generateDynamicXPath(Element element) {
        if (element == null) return "";

        StringBuilder xpath = new StringBuilder();
        while (element != null) {
            String tagName = element.tagName();
            String predicate = getDynamicPredicate(element);
            xpath.insert(0, "/" + tagName + predicate);
            element = element.parent();
        }
        return "/" + xpath.toString();
    }

    private static String getDynamicPredicate(Element element) {
        // Prioritize attributes for dynamic XPath: id, name, class, role, aria-label, data-*
        if (!element.id().isEmpty()) {
            return "[@id='" + element.id() + "']";
        }
        if (element.hasAttr("name") && !element.attr("name").isEmpty()) {
            return "[@name='" + element.attr("name") + "']";
        }
        if (!element.className().isEmpty()) {
            String firstClass = element.className().split(" ")[0];
            return "[contains(@class, '" + firstClass + "')]";
        }
        if (element.hasAttr("role") && !element.attr("role").isEmpty()) {
            return "[@role='" + element.attr("role") + "']";
        }
        if (element.hasAttr("aria-label") && !element.attr("aria-label").isEmpty()) {
            return "[@aria-label='" + element.attr("aria-label") + "']";
        }
        // Check for data-* attributes
        for (String attr : element.attributes().asList().stream().map(attr -> attr.getKey()).filter(k -> k.startsWith("data-")).toList()) {
            return "[@" + attr + "='" + element.attr(attr) + "']";
        }
        // Fallback to index if no unique attributes
        int index = getElementIndex(element);
        return index > 0 ? "[" + index + "]" : "";
    }

    private static int getElementIndex(Element element) {
        if (element.parent() == null) return 0; // Handle root element
        int index = 0;
        String tagName = element.tagName();
        for (Element sibling : element.parent().children()) {
            if (sibling.tagName().equals(tagName)) {
                index++;
                if (sibling == element) {
                    return index;
                }
            }
        }
        return index;
    }

    private static void writeToFile(Map<String, Map<String, String>> xpathMap) throws IOException {
        try (FileWriter writer = new FileWriter(OUTPUT_FILE)) {
            for (Map.Entry<String, Map<String, String>> pageEntry : xpathMap.entrySet()) {
                String pageName = pageEntry.getKey();
                for (Map.Entry<String, String> elementEntry : pageEntry.getValue().entrySet()) {
                    writer.write(pageName + "->" + elementEntry.getKey() + "->" + elementEntry.getValue() + "\n");
                }
            }
        }
    }

    private static void sendToOllama(Map<String, Map<String, String>> xpathMap) throws IOException, InterruptedException {
        // Convert map to JSON
        Gson gson = new Gson();
        String  jsonPayload = gson.toJson(xpathMap);
        JsonObject body = new JsonObject();
        body.addProperty("model", "qwen2.5-coder:latest");
        body.addProperty("prompt", "Following is a map of xpaths of page in format, page-name->element-name->xpath. For the given map optimize only the xpaths and keep all other values unchanged: " + jsonPayload);

        String requestBody = body.toString();
        //String requestBody = "{ \"model\": \"llama3.2:3b\", \"prompt\": \"For the given map update all the xpaths to dynamic xpaths: "+ jsonPayload +" \" }";

        // Create HTTP client and request
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(OLLAMA_URL))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        // Send request and get response
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        System.out.println("Ollama response: " + response.body());
    }
}