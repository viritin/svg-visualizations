package org.vaadin.svgvis;

import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import in.virit.color.RgbColor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@Route("precipitation")
@PageTitle("Turun sade-ennuste")
public class PrecipitationTestUI extends VerticalLayout {

    private static final ZoneId ZONE = ZoneId.of("Europe/Helsinki");
    private static final Locale FINNISH = Locale.forLanguageTag("fi-FI");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d.M.uuuu", FINNISH);
    private static final Duration HOUR = Duration.ofHours(1);
    private static final RgbColor RAIN_COLOR = new RgbColor(44, 110, 171);

    private record Day(LocalDate date, double[] hourly) {
        double total() {
            return Arrays.stream(hourly).sum();
        }

        Instant start() {
            return date.atStartOfDay(ZONE).toInstant();
        }
    }

    public PrecipitationTestUI() {
        setWidthFull();
        setMaxWidth("48rem");
        getStyle().set("margin-inline", "auto");

        List<Day> days = loadForecast();
        Day rainyDay = days.stream().max(Comparator.comparingDouble(Day::total)).orElseThrow();

        add(new H2("Turun sade-ennuste"));
        add(new Paragraph("Ennuste 14.12.2026 klo 15.41 Suomen aikaa"));
        add(new H3("Tuntikertymät " + DATE.format(rainyDay.date())));
        add(hourlyChart(rainyDay));
        add(new Paragraph(String.format(FINNISH, "Vuorokauden kertymä %.1f mm", rainyDay.total())));
        add(new H3("Vuorokausikertymät " + DATE.format(days.getFirst().date()) + "–" + DATE.format(days.getLast().date())));
        add(dailyChart(days));

        Anchor source = new Anchor("https://www.ilmatieteenlaitos.fi/avoin-data-lisenssi",
                "Ilmatieteen laitoksen avoin data · Turun piste-ennuste (PAL) · CC BY 4.0");
        add(source);
    }

    private SvgSparkLine hourlyChart(Day day) {
        Instant start = day.start();
        SvgSparkLine chart = chart("turku-hourly-rain", start, start.plus(Duration.ofDays(1)));
        chart.setTimeScale("00.00", "24.00");
        chart.setMinScaleMax(1.5);
        for (int hour : List.of(6, 12, 18)) {
            chart.addVerticalMarker(start.plus(hour, ChronoUnit.HOURS), null, "%02d.00".formatted(hour));
        }
        List<SvgSparkLine.DataPoint> points = new ArrayList<>();
        for (int hour = 0; hour < day.hourly().length; hour++) {
            points.add(SvgSparkLine.DataPoint.of(start.plus(hour, ChronoUnit.HOURS), day.hourly()[hour]));
        }
        chart.addBarSeries(points, RAIN_COLOR, SvgSparkLine.BarStyle.FILLED, HOUR);
        return chart;
    }

    private SvgSparkLine dailyChart(List<Day> days) {
        Instant end = days.getLast().date().plusDays(1).atStartOfDay(ZONE).toInstant();
        SvgSparkLine chart = chart("turku-daily-rain", days.getFirst().start(), end);
        chart.setDayGrid(ZONE, FINNISH);
        List<SvgSparkLine.DataPoint> points = days.stream()
                .map(day -> SvgSparkLine.DataPoint.of(day.start(), day.total())).toList();
        chart.addBarSeries(points, RAIN_COLOR, SvgSparkLine.BarStyle.OUTLINED, Duration.ofDays(1));
        return chart;
    }

    private SvgSparkLine chart(String id, Instant start, Instant end) {
        SvgSparkLine chart = new SvgSparkLine(176);
        chart.setId(id);
        chart.setXRange(start, end);
        chart.setUnit(" mm");
        return chart;
    }

    private static List<Day> loadForecast() {
        var resource = PrecipitationTestUI.class.getResourceAsStream("/turku-precipitation.txt");
        if (resource == null) {
            throw new IllegalStateException("Missing Turku precipitation forecast");
        }
        try (var reader = new BufferedReader(new InputStreamReader(resource, StandardCharsets.UTF_8))) {
            return reader.lines().filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .map(line -> {
                        String[] columns = line.split(" ");
                        double[] hourly = Arrays.stream(columns, 1, columns.length)
                                .mapToDouble(Double::parseDouble).toArray();
                        return new Day(LocalDate.parse(columns[0]), hourly);
                    }).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
