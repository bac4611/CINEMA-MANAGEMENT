package com.cinema.management.controller.home;

import com.cinema.management.model.viewmodel.home.MovieViewModel;
import com.cinema.management.service.home.HomeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "sepay.webhook-api-key=catalog-test-only",
        "spring.web.resources.chain.enabled=true",
        "spring.web.resources.chain.strategy.content.enabled=true",
        "spring.web.resources.chain.strategy.content.paths=/css/**,/js/**",
        "spring.web.resources.cache.cachecontrol.max-age=1h"
})
class CatalogPageIntegrationTests {
    @Autowired private WebApplicationContext context;
    @MockitoBean private HomeService home;
    @LocalServerPort private int port;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 11, 31, 100, 500})
    void rendersBoundedHomePagesAndKeepsHeroIndependent(int count) throws Exception {
        when(home.getHomeMovies()).thenReturn(cards(1, count));
        String first = mvc.perform(get("/home"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(Math.min(10, count), occurrences(first, "class=\"movie-gallery__col\""));
        assertEquals(Math.min(4, count), occurrences(first, "class=\"slider-slide(?: is-active)?\""));
        assertEquals(count == 0 ? 0 : 1, occurrences(first, "fetchpriority=\"high\""));
        assertEquals(Math.max(0, Math.min(4, count) - 1) * 2, occurrences(first, "data-slide-poster="));
        if (count == 0) {
            assertTrue(first.contains("Hiện chưa có phim nào."));
        } else {
            assertTrue(first.contains("Chưa phân loại"));
            assertTrue(first.contains("/t/p/w342/"));
        }

        String last = mvc.perform(get("/home").param("page", "999"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        int lastSize = count == 0 ? 0 : (count - 1) % 10 + 1;
        assertEquals(lastSize, occurrences(last, "class=\"movie-gallery__col\""));
        assertEquals(Math.min(4, count), occurrences(last, "class=\"slider-slide(?: is-active)?\""));
        if (count > 10) {
            assertTrue(first.contains("/home?page=2#now-showing"));
            assertTrue(last.contains("/movies/details?id=" + count + "\""));
        }
    }

    @Test
    void pagesEachMovieListingIndependentlyAndKeepsBookingLink() throws Exception {
        List<MovieViewModel> now = cards(1, 31);
        List<MovieViewModel> soon = cards(101, 11);
        when(home.getMovieCatalog()).thenReturn(new HomeService.MovieCatalog(now.subList(0, 4), now, soon));

        String html = mvc.perform(get("/movies").param("nowPage", "3").param("soonPage", "2"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/movies?nowPage=4&amp;soonPage=2#now-showing")))
                .andExpect(content().string(containsString("/movies?soonPage=1&amp;nowPage=3#coming-soon")))
                .andExpect(content().string(containsString("action=\"/booking/select-showtime\"")))
                .andExpect(content().string(containsString("/movies/details?id=111\"")))
                .andReturn().getResponse().getContentAsString();
        assertEquals(11, occurrences(html, "class=\"movie-card\""));
        assertEquals(4, occurrences(html, "class=\"movie-hero__slide(?: is-active)?\""));
        assertEquals(1, occurrences(html, "fetchpriority=\"high\""));
    }

    @Test
    void usesVersionedStaticResourcesAndServesCacheHeaders() throws Exception {
        when(home.getHomeMovies()).thenReturn(List.of());
        String baseUrl = "http://localhost:" + port;
        try (var client = HttpClient.newHttpClient()) {
            var pageRequest = HttpRequest.newBuilder(URI.create(baseUrl + "/home")).build();
            var page = client.send(pageRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, page.statusCode());
            var css = Pattern.compile("href=\"(/css/home-[a-f0-9]+\\.css)\"").matcher(page.body());
            assertTrue(css.find(), () -> page.body().lines().filter(line -> line.contains("/css/"))
                    .collect(java.util.stream.Collectors.joining("\n")));
            var request = HttpRequest.newBuilder(URI.create(baseUrl + css.group(1))).build();
            var asset = client.send(request, HttpResponse.BodyHandlers.discarding());
            assertEquals(200, asset.statusCode());
            assertTrue(asset.headers().firstValue("Cache-Control").orElse("").contains("max-age=3600"));
        }
    }

    private static List<MovieViewModel> cards(int firstId, int count) {
        return IntStream.range(firstId, firstId + count).mapToObj(id -> {
            var movie = new MovieViewModel();
            movie.setMovieId(id);
            movie.setTitle("Phim " + id + "TựaPhimRấtDài".repeat(12));
            movie.setPosterUrl(id % 2 == 0 ? null : "https://image.tmdb.org/t/p/original/test.jpg");
            movie.setReleaseDate(LocalDate.of(2026, 1, 1));
            movie.setGenre(null);
            movie.setMovieCast(null);
            movie.setMovieDirector(null);
            return movie;
        }).toList();
    }

    private static long occurrences(String html, String pattern) {
        return Pattern.compile(pattern).matcher(html).results().count();
    }
}
