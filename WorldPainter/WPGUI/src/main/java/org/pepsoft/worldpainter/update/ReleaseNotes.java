package org.pepsoft.worldpainter.update;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts the notes of a release on GitHub, which are in Markdown, to HTML which Swing can display. Only what is common in
 * release notes is supported; anything else is displayed as it is.
 */
final class ReleaseNotes {
    private ReleaseNotes() {
        // Prevent instantiation
    }

    static String toHtml(String markdown) {
        final StringBuilder html = new StringBuilder();
        String openTag = null;
        for (String line: markdown.split("\\R")) {
            final Matcher heading = HEADING.matcher(line), item = ITEM.matcher(line);
            final String tag, text;
            if (line.trim().isEmpty()) {
                // The next line starts a new paragraph, but may continue a list
                if ("p".equals(openTag)) {
                    html.append("</p>");
                    openTag = null;
                }
                continue;
            } else if (heading.matches()) {
                tag = null;
                text = "<p><b>" + formatText(heading.group(1)) + "</b></p>";
            } else if (item.matches()) {
                tag = Character.isDigit(item.group(1).charAt(0)) ? "ol" : "ul";
                text = "<li>" + formatText(item.group(2)) + "</li>";
            } else if ((openTag != null) && (! openTag.equals("p")) && Character.isWhitespace(line.charAt(0))) {
                // The rest of a list item
                html.insert(html.length() - "</li>".length(), "<br>" + formatText(line.trim()));
                continue;
            } else {
                tag = "p";
                text = ("p".equals(openTag) ? "<br>" : "") + formatText(line.trim());
            }
            if ((openTag != null) && (! openTag.equals(tag))) {
                html.append("</").append(openTag).append('>');
            }
            if ((tag != null) && (! tag.equals(openTag))) {
                html.append('<').append(tag).append('>');
            }
            openTag = tag;
            html.append(text);
        }
        if (openTag != null) {
            html.append("</").append(openTag).append('>');
        }
        return "<html><body>" + html + "</body></html>";
    }

    private static String formatText(String text) {
        // Set the code and the links apart, because nothing in there should be formatted
        final List<String> parts = new ArrayList<>();
        final Matcher matcher = CODE_OR_LINK.matcher(text.replace(PLACEHOLDER, ' '));
        final StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            if (matcher.group(1) != null) {
                parts.add("<code>" + escape(matcher.group(1)) + "</code>");
            } else if (matcher.group(2) != null) {
                parts.add("<a href=\"" + escape(matcher.group(3)) + "\">" + formatStyle(escape(matcher.group(2))) + "</a>");
            } else {
                parts.add("<a href=\"" + escape(matcher.group()) + "\">" + escape(matcher.group()) + "</a>");
            }
            matcher.appendReplacement(result, String.valueOf(PLACEHOLDER));
        }
        matcher.appendTail(result);
        String html = formatStyle(escape(result.toString()));
        for (String part: parts) {
            html = html.replaceFirst(String.valueOf(PLACEHOLDER), Matcher.quoteReplacement(part));
        }
        return html;
    }

    private static String formatStyle(String html) {
        html = BOLD.matcher(html).replaceAll("<b>$2</b>");
        return ITALIC.matcher(html).replaceAll("<i>$2</i>");
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static final char PLACEHOLDER = '\uFFFC';
    private static final Pattern HEADING = Pattern.compile(" {0,3}#{1,6}\\s+(.*?)\\s*#*\\s*"),
            ITEM = Pattern.compile("\\s*([*+-]|\\d{1,3}[.)])\\s+(.*)"),
            CODE_OR_LINK = Pattern.compile("`([^`]+)`|\\[([^\\]]+)]\\((https://[^\\s)]+)\\)|https://[^\\s<>()\"]*[^\\s<>()\".,:;!?*_]"),
            BOLD = Pattern.compile("(\\*\\*|__)(?=\\S)(.+?)(?<=\\S)\\1"),
            ITALIC = Pattern.compile("(?<![\\w*])([*_])(?=[^\\s*_])(.+?)(?<=[^\\s*_])\\1(?![\\w*])");
}
