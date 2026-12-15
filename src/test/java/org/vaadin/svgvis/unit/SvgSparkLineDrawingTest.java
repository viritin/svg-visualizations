package org.vaadin.svgvis.unit;

import com.vaadin.browserless.BrowserlessTest;
import com.vaadin.browserless.internal.MockVaadin;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.dom.Element;
import org.junit.jupiter.api.Test;
import org.vaadin.svgvis.SvgSparkLine;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What draw() produces, and when the chart draws itself. Colours are set as
 * write-only attributes that only the browser sees, so they are checked in the
 * browser; the rest is visible here.
 */
public class SvgSparkLineDrawingTest extends BrowserlessTest {

    private UI ui() {
        return UI.getCurrent();
    }

    /** A round trip, which runs what Vaadin runs just before a response. */
    private void respond() {
        MockVaadin.clientRoundtrip();
    }

    private static Optional<Element> part(SvgSparkLine chart, String className) {
        return chart.getElement().getChildren()
                .filter(e -> e.getClassList().contains(className)).findFirst();
    }

    @Test
    public void thePartsAreNamedAndTheGridIsFaint() {
        SvgSparkLine chart = new SvgSparkLine(100);
        chart.setData(1, 3, 2);
        chart.setTitle("Temperature");
        chart.draw();

        Element line = part(chart, "sparkline-line").orElseThrow();
        assertEquals("non-scaling-stroke", line.getAttribute("vector-effect"));
        assertEquals("0.25", part(chart, "sparkline-grid").orElseThrow().getAttribute("stroke-opacity"));
        assertEquals("0.7", part(chart, "sparkline-label").orElseThrow().getAttribute("fill-opacity"));
        assertTrue(part(chart, "sparkline-title").isPresent());
    }

    @Test
    public void lineStylesAreSetPerSeries() {
        SvgSparkLine chart = new SvgSparkLine(350, 140);
        chart.setLineStyle(SvgSparkLine.LineStyle.DOTTED);
        chart.setData(1, 3, 5);
        var points = List.of(SvgSparkLine.DataPoint.of(0, 2), SvgSparkLine.DataPoint.of(1, 4));
        chart.addSeries(points, null, SvgSparkLine.LineStyle.DASHED);
        chart.addSeries(points, null);
        chart.draw();

        Element primary = part(chart, "sparkline-line").orElseThrow();
        Element dashed = part(chart, "sparkline-series-2").orElseThrow();
        assertEquals("1 4", primary.getAttribute("stroke-dasharray"));
        assertTrue(primary.getClassList().contains("sparkline-dotted"));
        assertEquals("5 4", dashed.getAttribute("stroke-dasharray"));
        assertTrue(dashed.getClassList().contains("sparkline-dashed"));
        assertFalse(part(chart, "sparkline-series-3").orElseThrow().hasAttribute("stroke-dasharray"));
    }

    @Test
    public void additionalSeriesDrawWithoutPrimaryData() {
        SvgSparkLine chart = new SvgSparkLine(100);
        ui().add(chart);
        chart.setData(List.of());
        chart.setTimeScale("Mon", "Sun");
        chart.addSeries(List.of(), null);
        chart.addSeries(List.of(SvgSparkLine.DataPoint.of(0, 10), SvgSparkLine.DataPoint.of(1, 15)), null);
        chart.addSeries(List.of(SvgSparkLine.DataPoint.of(0, 12), SvgSparkLine.DataPoint.of(1, 20)), null);
        respond();

        assertTrue(part(chart, "sparkline-line").isEmpty());
        assertTrue(part(chart, "sparkline-series-2").isEmpty());
        assertTrue(part(chart, "sparkline-series-3").isPresent());
        assertEquals(List.of("10.0", "20.0"), labels(chart, "sparkline-line-label"));
        assertTrue(labels(chart, "sparkline-label").containsAll(List.of("Mon", "Sun")));

        chart.addSeriesWithOwnScale(
                List.of(SvgSparkLine.DataPoint.of(0, 1000), SvgSparkLine.DataPoint.of(1, 1010)), null, " hPa");
        respond();

        assertTrue(part(chart, "sparkline-series-2").isPresent());
        assertTrue(labels(chart, "sparkline-line-label").isEmpty());
        assertEquals(List.of("1000.0 hPa", "1010.0 hPa"), spans(chart, "sparkline-series-label"));
    }

    @Test
    public void theScaleIsTheSameInEveryLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("fi-FI"));
            SvgSparkLine chart = new SvgSparkLine(100);
            chart.setData(20.25, 21.5);
            chart.draw();
            List<String> labels = chart.getElement().getChildren()
                    .filter(e -> e.getClassList().contains("sparkline-label"))
                    .map(Element::getText).toList();
            assertTrue(labels.contains("21.5"), labels.toString());
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    public void changesDrawThemselvesOncePerResponse() {
        SvgSparkLine chart = new SvgSparkLine(100);
        ui().add(chart);
        chart.setData(1, 3, 2);
        chart.setTitle("Temperature");
        assertEquals(0, chart.getElement().getChildCount(), "nothing drawn before the response");

        respond();
        assertTrue(part(chart, "sparkline-line").isPresent());
        assertTrue(part(chart, "sparkline-title").isPresent(), "the title set after the data is in the same drawing");
    }

    /** The data is gone after drawing; redrawing for a new title would leave an empty chart. */
    @Test
    public void aSettingChangedAfterDrawingDoesNotWipeTheChart() {
        SvgSparkLine chart = new SvgSparkLine(100);
        ui().add(chart);
        chart.setData(1, 3, 2);
        respond();

        chart.setTitle("Later");
        respond();
        assertTrue(part(chart, "sparkline-line").isPresent());

        chart.setData(4, 5, 6);
        respond();
        assertTrue(part(chart, "sparkline-title").isPresent(), "the title shows with the next data");
    }

    /** Once, every attach drew again with the dropped data, wiping a chart that was moved. */
    @Test
    public void aChartSurvivesBeingDetachedAndAttachedAgain() {
        SvgSparkLine chart = new SvgSparkLine(100);
        ui().add(chart);
        chart.setData(1, 3, 2);
        respond();

        ui().remove(chart);
        ui().add(chart);
        respond();
        assertTrue(part(chart, "sparkline-line").isPresent());
    }

    /** Humidity and pressure in one chart: each against its own scale, labelled at its own edge. */
    @Test
    public void aSeriesWithItsOwnScaleIsLabelledAtTheRight() {
        SvgSparkLine chart = new SvgSparkLine(100);
        chart.setData(40, 45, 50);
        chart.setUnit(" % RH");
        chart.addSeriesWithOwnScale(List.of(SvgSparkLine.DataPoint.of(0, 1009.8), SvgSparkLine.DataPoint.of(1, 1011.4)),
                null, " hPa");
        chart.draw();

        List<String> left = labels(chart, "sparkline-line-label");
        List<String> right = spans(chart, "sparkline-series-label");
        assertEquals(List.of("40.0 % RH", "50.0 % RH"), left, "the primary scale, not stretched by the pressure");
        assertEquals(List.of("1009.8 hPa", "1011.4 hPa"), right);
    }

    /** Gaps are opt in: off, the curve runs through; on, it breaks and a dashed line bridges it. */
    @Test
    public void gapsAreBridgedOnlyWhenAskedFor() {
        List<SvgSparkLine.DataPoint> gappy = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) gappy.add(SvgSparkLine.DataPoint.of(i, i % 3));
        for (int i = 0; i < 10; i++) gappy.add(SvgSparkLine.DataPoint.of(500 + i, i % 3));

        SvgSparkLine plain = new SvgSparkLine(100);
        plain.setData(gappy);
        plain.draw();
        assertTrue(part(plain, "sparkline-gap").isEmpty());

        SvgSparkLine withGaps = new SvgSparkLine(100);
        withGaps.setShowGaps(true);
        withGaps.setData(gappy);
        withGaps.draw();
        assertTrue(part(withGaps, "sparkline-gap").isPresent());
    }

    /** Four lines in one chart: every own scale gets its numbers, side by side at the right. */
    @Test
    public void everySeriesWithItsOwnScaleIsLabelled() {
        SvgSparkLine chart = new SvgSparkLine(100);
        chart.setData(40, 50);
        chart.addSeriesWithOwnScale(List.of(SvgSparkLine.DataPoint.of(0, 1000), SvgSparkLine.DataPoint.of(1, 1010)), null, " hPa");
        chart.addSeriesWithOwnScale(List.of(SvgSparkLine.DataPoint.of(0, 2.9), SvgSparkLine.DataPoint.of(1, 3.1)), null, " V");
        chart.addSeriesWithOwnScale(List.of(SvgSparkLine.DataPoint.of(0, -60), SvgSparkLine.DataPoint.of(1, -40)), null, " dBm");
        chart.draw();

        assertEquals(List.of("1000.0 hPa", "2.9 V", "-60.0 dBm", "1010.0 hPa", "3.1 V", "-40.0 dBm"),
                spans(chart, "sparkline-series-label"), "the bottom row, then the top row");
        assertEquals(List.of("3.1 V"), spans(chart, "sparkline-series-label-3").subList(1, 2),
                "each series' labels are numbered like its line");
        assertTrue(part(chart, "sparkline-series-4").isPresent());
    }

    @Test
    public void timeGridUsesLocalMidnightsAndClipsMarkers() {
        SvgSparkLine chart = new SvgSparkLine(700, 140);
        ZoneId zone = ZoneId.of("Europe/Helsinki");
        LocalDate monday = LocalDate.of(2026, 3, 23);
        Instant start = monday.atStartOfDay(zone).toInstant();
        Instant end = monday.plusWeeks(1).atStartOfDay(zone).toInstant();
        chart.setDayGrid(zone, Locale.ENGLISH);
        chart.addVerticalMarker(start.plusSeconds(3600), null, "now");
        chart.addVerticalMarker(end.plusSeconds(3600), null, "outside");
        chart.setXRange(start, end);
        chart.setData(new Instant[]{start, end}, new double[]{1, 2});
        chart.draw();

        assertEquals(6, chart.getElement().getChildren()
                .filter(e -> e.getClassList().contains("sparkline-day")).count());
        assertEquals(List.of("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"),
                labels(chart, "sparkline-day-label"));
        List<Double> dayWidths = chart.getElement().getChildren()
                .filter(e -> e.getClassList().contains("sparkline-day-label"))
                .map(e -> Double.parseDouble(e.getAttribute("data-day-width"))).toList();
        assertEquals(700.0 * 24 / 167, dayWidths.getFirst(), 1e-6);
        assertEquals(700.0 * 23 / 167, dayWidths.getLast(), 1e-6);
        assertEquals(List.of("now"), labels(chart, "sparkline-marker-label"));
        assertEquals("0.25", part(chart, "sparkline-marker").orElseThrow().getAttribute("stroke-opacity"));

        chart.clearXRange();
        chart.setData(new Instant[]{start, end}, new double[]{1, 2});
        chart.draw();
        assertTrue(part(chart, "sparkline-day").isEmpty());
        assertTrue(part(chart, "sparkline-marker").isEmpty());
    }

    @Test
    public void barsUseAZeroBasedScaleAndOmitDryAndMissingBuckets() {
        Instant start = Instant.parse("2026-03-23T00:00:00Z");
        Duration hour = Duration.ofHours(1);
        SvgSparkLine chart = new SvgSparkLine(350, 140);
        chart.setXRange(start, start.plus(Duration.ofDays(1)));
        chart.setMinScaleMax(1);
        chart.setUnit(" mm");
        ui().add(chart);
        chart.addBarSeries(List.of(
                SvgSparkLine.DataPoint.of(start, 0.15),
                SvgSparkLine.DataPoint.of(start.plus(hour), 0),
                SvgSparkLine.DataPoint.of(start.plus(hour.multipliedBy(2)), Double.NaN),
                SvgSparkLine.DataPoint.of(start.minus(hour), 30)), null, SvgSparkLine.BarStyle.FILLED, hour);
        respond();

        assertEquals(List.of("0.0 mm", "1.0 mm"), labels(chart, "sparkline-line-label"));
        assertTrue(part(chart, "sparkline-line").isEmpty());
        assertEquals(1, part(chart, "sparkline-bars-2").orElseThrow().getChildCount());

        chart.addBarSeries(List.of(SvgSparkLine.DataPoint.of(start, 0)), null, SvgSparkLine.BarStyle.FILLED, hour);
        respond();

        assertTrue(part(chart, "sparkline-bars").isEmpty());
        assertEquals(List.of("0.0 mm", "1.0 mm"), labels(chart, "sparkline-line-label"));
    }

    @Test
    public void outlinedBarsUseAnIndependentScaleBehindTheLines() {
        Instant start = Instant.parse("2026-03-23T00:00:00Z");
        Duration hour = Duration.ofHours(1);
        SvgSparkLine chart = new SvgSparkLine(350, 140);
        chart.setXRange(start, start.plus(hour.multipliedBy(3)));
        chart.setMinScaleMax(1);
        chart.setData(new Instant[]{start, start.plus(hour)}, new double[]{-5, 5});
        chart.addSeries(List.of(SvgSparkLine.DataPoint.of(start, 2)), null);
        chart.addBarSeriesWithOwnScale(List.of(
                SvgSparkLine.DataPoint.of(start, 0.1),
                SvgSparkLine.DataPoint.of(start.plus(hour), 0.15),
                SvgSparkLine.DataPoint.of(start.plus(hour.multipliedBy(2)), 0.12)),
                null, SvgSparkLine.BarStyle.OUTLINED, hour, " mm", List.of(0.2, 1.0, 0.2));
        chart.draw();

        assertEquals(List.of("-5.0", "5.0"), labels(chart, "sparkline-line-label"));
        assertEquals(List.of("0.0 mm", "1.0 mm"), spans(chart, "sparkline-series-label-3"));
        Element bars = part(chart, "sparkline-bars-3").orElseThrow();
        assertEquals("0.2", bars.getAttribute("fill-opacity"));
        assertEquals(2, bars.getChildCount());
        assertEquals("0.2", bars.getChild(0).getAttribute("opacity"));
        List<Element> children = chart.getElement().getChildren().toList();
        assertTrue(children.indexOf(bars) < children.indexOf(part(chart, "sparkline-series-2").orElseThrow()));
        assertTrue(children.indexOf(bars) < children.indexOf(part(chart, "sparkline-line").orElseThrow()));
    }

    @Test
    public void edgeBucketsExtendTheDrawnAxisWithoutIncludingOutsideBuckets() {
        Instant start = Instant.parse("2026-03-23T00:00:00Z");
        Duration hour = Duration.ofHours(1);
        SvgSparkLine chart = new SvgSparkLine(300, 140);
        chart.setXRange(start.plusSeconds(1800), start.plusSeconds(5400));
        chart.addBarSeries(List.of(
                SvgSparkLine.DataPoint.of(start.minus(hour), 10),
                SvgSparkLine.DataPoint.of(start, 0),
                SvgSparkLine.DataPoint.of(start.plus(hour), 1.2),
                SvgSparkLine.DataPoint.of(start.plus(hour.multipliedBy(2)), 20)),
                null, SvgSparkLine.BarStyle.OUTLINED, hour);

        assertTrue(chart.getTimeAt(0.5).isEmpty());
        ui().add(chart);
        respond();
        assertEquals(start, chart.getTimeAt(0).orElseThrow(), "the dry edge bucket still defines the axis");
        assertEquals(start.plus(hour), chart.getTimeAt(0.5).orElseThrow());
        assertEquals(start.plus(hour.multipliedBy(2)), chart.getTimeAt(1).orElseThrow());
        assertEquals(List.of("0.0", "1.2"), labels(chart, "sparkline-line-label"));
    }

    /** The texts of the spans with the class, row by row. */
    private static List<String> spans(SvgSparkLine chart, String className) {
        return chart.getElement().getChildren()
                .flatMap(Element::getChildren)
                .filter(e -> e.getClassList().contains(className))
                .map(Element::getText).toList();
    }

    private static List<String> labels(SvgSparkLine chart, String className) {
        return chart.getElement().getChildren()
                .filter(e -> e.getClassList().contains(className))
                .map(Element::getText).toList();
    }
}
