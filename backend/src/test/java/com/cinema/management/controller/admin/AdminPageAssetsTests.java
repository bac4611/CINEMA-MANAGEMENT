package com.cinema.management.controller.admin;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** The admin pages load only the icons and styles they use, so a new one has to be added to both lists. */
class AdminPageAssetsTests {
    private static final Path FRONTEND = Path.of("../frontend");
    private static final Path LAYOUT = FRONTEND.resolve("templates/layouts/admin.html");

    @Test
    void everyIconIsPartOfTheFont() throws IOException {
        var used = new TreeSet<String>();
        for (String page : pages()) {
            Pattern.compile("material-symbols-outlined[^>]*>\\s*([a-z0-9_]+)\\s*<").matcher(page).results().forEach(icon -> used.add(icon.group(1)));
        }
        var names = Pattern.compile("icon_names=([a-z0-9_,]+)").matcher(Files.readString(LAYOUT));
        assertTrue(names.find());
        assertEquals(String.join(",", used), names.group(1), "Google asks for alphabetical order");
    }

    @Test
    void everyTailwindClassIsPartOfTheStyleSheet() throws IOException {
        String css = Files.readString(FRONTEND.resolve("static/css/admin.css")).replace("\\", "");
        // Classes that only Tailwind provides; the pages have their own names for everything else.
        var tailwind = Pattern.compile("(?:[a-z]+:)*-?(?:p|m|px|py|pt|pb|pl|pr|mx|my|mt|mb|ml|mr|w|h|gap|grid-cols|max-w|min-h|min-w|bg|text|border|rounded|flex|font|leading|tracking|space-[xy]|overflow|items|justify|shrink)-[\\w./\\[\\]%-]+");
        var missing = new TreeSet<String>();
        for (String page : pages()) {
            Pattern.compile("class=\"([^\"]*)\"").matcher(page).results().flatMap(list -> Arrays.stream(list.group(1).split("\\s+")))
                    .filter(name -> tailwind.matcher(name).matches() && !css.contains("." + name)).forEach(missing::add);
        }
        assertEquals(Set.of(), missing, "Build the style sheet again, see frontend/tailwind/admin.config.js");
    }

    private static List<String> pages() throws IOException {
        var pages = new ArrayList<>(List.of(Files.readString(LAYOUT)));
        try (Stream<Path> files = Files.walk(FRONTEND.resolve("templates/admin"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".html")).toList()) pages.add(Files.readString(file));
        }
        return pages;
    }
}
