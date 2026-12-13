package com.github.viktor235.schedalertbot.web;

import com.github.viktor235.schedalertbot.utils.exception.AppException;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.seimicrawler.xpath.JXDocument;
import org.seimicrawler.xpath.JXNode;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;

@Service
@Slf4j
public class XpathScraper {

    public Document parseDocument(String url) {
        try {
            return Jsoup.connect(url).get();
        } catch (IOException e) {
            throw new ScraperException("Error while accessing document '%s': %s".formatted(url, e.getMessage()), e);
        }
    }

    /**
     * Fetches the page and selects a list of items, telling an empty list from broken markup.
     *
     * @param itemXpath  selects the items
     * @param emptyXpath selects the marker the page shows when the list is legitimately empty;
     *                   checked only when no item is found
     * @return the items, or an empty list if no item is found and the empty-list marker is present
     * @throws ScraperException   if the page cannot be fetched or parsed
     * @throws BrokenPageException if no item is found and the marker is absent
     */
    public Elements parseList(String url, String itemXpath, String emptyXpath) {
        Document doc = parseDocument(url);
        Elements items;
        try {
            items = doc.selectXpath(itemXpath);
            if (!items.isEmpty() || !doc.selectXpath(emptyXpath).isEmpty()) {
                return items;
            }
        } catch (Exception e) {
            throw new ScraperException("Error while parsing page '%s': %s".formatted(url, e.getMessage()), e);
        }
        throw new BrokenPageException("No items by XPath '%s' and no empty-list marker by XPath '%s' on page '%s'"
                .formatted(itemXpath, emptyXpath, url));
    }

    public String getString(Element el, String xpath) {
        String text = extractStrings(el, xpath).stream()
                .findFirst()
                .orElse("");
        log.debug("XPath '{}', text '{}'", xpath, text);
        return text;
    }

    /**
     * Like {@link #getString}, but the value must not be blank
     *
     * @throws BrokenPageException if the XPath matches nothing or only blank text
     */
    public String getRequiredString(Element el, String xpath) {
        String text = getString(el, xpath);
        if (text.isBlank()) {
            throw new BrokenPageException("No value by XPath '%s' in element '%s'".formatted(xpath, el.cssSelector()));
        }
        return text;
    }

    public List<String> getStrings(Element el, String xpath) {
        List<String> txts = extractStrings(el, xpath);
        log.debug("XPath '{}', texts: {}", xpath, txts);
        return txts;
    }

    private static List<String> extractStrings(Element element, String xpath) {
        try {
            JXDocument doc = new JXDocument(new Elements(element));
            List<JXNode> nodes = doc.selN(xpath);

            return nodes.stream()
                    .map(node -> node.isElement()
                            ? node.asElement().text()
                            : node.toString())
                    .toList();
        } catch (Exception e) {
            throw new ScraperException("Error while extracting by XPath '%s': %s"
                    .formatted(xpath, e.getMessage()), e);
        }
    }
}
