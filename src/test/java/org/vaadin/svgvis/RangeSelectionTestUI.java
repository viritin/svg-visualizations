package org.vaadin.svgvis;

import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import in.virit.color.RgbColor;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

@Route("range-selection")
@PageTitle("Kaavion aluevalinta")
public class RangeSelectionTestUI extends VerticalLayout {

    private static final Instant START = Instant.parse("2026-12-14T22:00:00Z");
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Locale FINNISH = Locale.forLanguageTag("fi-FI");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH.mm")
            .withZone(ZoneId.of("Europe/Helsinki"));
    private static final String NO_SELECTION = "Valitse aikaväli.";
    private static final double[] RAIN = {
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.1, 0.2, 0.2, 0.6, 0.9, 1.2, 0.8, 0.3, 0.3, 0, 0, 0
    };

    public RangeSelectionTestUI() {
        setMaxWidth("48rem");
        getStyle().set("margin-inline", "auto");
        add(new H2("Kaavion aluevalinta"),
                new Paragraph("Maalaa aikaväli vetämällä kaaviossa vaakasuunnassa. Tyhjennä valinta napauttamalla kaaviota."),
                temperatures(), precipitation());
    }

    private VerticalLayout temperatures() {
        List<SvgSparkLine.DataPoint> points = IntStream.rangeClosed(0, 24)
                .mapToObj(hour -> SvgSparkLine.DataPoint.of(START.plus(hour, ChronoUnit.HOURS),
                        2 + 3 * Math.cos((hour - 15) * Math.PI / 12)))
                .toList();
        SvgSparkLine chart = chart("temperature-range", " °C");
        chart.setLineColor(new RgbColor(171, 75, 43));
        chart.setData(points);
        Paragraph result = result("temperature-selection");
        chart.setRangeSelectionClearListener(() -> result.setText(NO_SELECTION));
        Paragraph cursor = new Paragraph("Napauta kaaviota siirtääksesi ristiosoitinta.");
        chart.setCrosshairListener(position -> chart.getTimeAt(position)
                .ifPresent(time -> cursor.setText("Ristiosoittimen aika " + CLOCK.format(time))));
        chart.setRangeSelectionListener(selection -> {
            Instant from = chart.getTimeAt(selection.startX()).orElseThrow();
            Instant to = chart.getTimeAt(selection.endX()).orElseThrow();
            var stats = points.stream()
                    .filter(point -> point.x() >= from.toEpochMilli() && point.x() <= to.toEpochMilli())
                    .mapToDouble(SvgSparkLine.DataPoint::y).summaryStatistics();
            result.setText(stats.getCount() == 0 ? "Valinnassa ei ole lämpötilamittauksia."
                    : String.format(FINNISH, "%s–%s · Keskiarvo %.1f °C · Minimi %.1f °C · Maksimi %.1f °C",
                            CLOCK.format(from), CLOCK.format(to), stats.getAverage(), stats.getMin(), stats.getMax()));
        });
        VerticalLayout section = section("Lämpötila", chart, result);
        section.add(cursor);
        return section;
    }

    private VerticalLayout precipitation() {
        List<SvgSparkLine.DataPoint> points = IntStream.range(0, RAIN.length)
                .mapToObj(hour -> SvgSparkLine.DataPoint.of(START.plus(hour, ChronoUnit.HOURS), RAIN[hour]))
                .toList();
        SvgSparkLine chart = chart("rain-range", " mm");
        chart.addBarSeries(points, new RgbColor(44, 110, 171), SvgSparkLine.BarStyle.FILLED, HOUR);
        Paragraph result = result("rain-selection");
        chart.setRangeSelectionClearListener(() -> result.setText(NO_SELECTION));
        chart.setRangeSelectionListener(selection -> {
            Instant from = chart.getTimeAt(selection.startX()).orElseThrow();
            Instant to = chart.getTimeAt(selection.endX()).orElseThrow();
            var hours = points.stream()
                    .filter(point -> point.x() >= from.toEpochMilli()
                            && point.x() + HOUR.toMillis() <= to.toEpochMilli())
                    .toList();
            if (hours.isEmpty()) {
                result.setText("Valinnassa ei ole kokonaista tuntia.");
                return;
            }
            double sum = hours.stream().mapToDouble(SvgSparkLine.DataPoint::y).sum();
            Instant first = Instant.ofEpochMilli((long) hours.getFirst().x());
            Instant lastEnd = Instant.ofEpochMilli((long) hours.getLast().x()).plus(HOUR);
            result.setText(String.format(FINNISH, "%s–%s · Sademäärä %.1f mm",
                    CLOCK.format(first), lastEnd.equals(START.plus(Duration.ofDays(1))) ? "24.00" : CLOCK.format(lastEnd), sum));
        });
        return section("Sademäärä kokonaisilta tunneilta", chart, result);
    }

    private SvgSparkLine chart(String id, String unit) {
        SvgSparkLine chart = new SvgSparkLine(200);
        chart.setId(id);
        chart.setXRange(START, START.plus(Duration.ofDays(1)));
        chart.setTimeScale("00.00", "24.00");
        chart.setUnit(unit);
        return chart;
    }

    private Paragraph result(String id) {
        Paragraph result = new Paragraph(NO_SELECTION);
        result.setId(id);
        result.getElement().setAttribute("role", "status");
        return result;
    }

    private VerticalLayout section(String title, SvgSparkLine chart, Paragraph result) {
        VerticalLayout section = new VerticalLayout(new H3(title), chart, result);
        section.setPadding(false);
        section.setMinHeight("50vh");
        return section;
    }
}
