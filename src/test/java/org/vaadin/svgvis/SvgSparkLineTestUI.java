package org.vaadin.svgvis;

import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.internal.StateTree;
import com.vaadin.flow.internal.StateTree.BeforeClientResponseEntry;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.router.RouterLink;
import in.virit.color.NamedColor;
import in.virit.color.RgbColor;
import org.vaadin.firitin.components.button.VButton;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Locale;

@Route
public class SvgSparkLineTestUI extends VerticalLayout {

    private Paragraph crosshairInfo = new Paragraph("Move mouse over interactive chart");

    public SvgSparkLineTestUI() {
        setWidthFull();
        add(new H3("SvgSparkLine Component Test"));
        add(new RouterLink("Turun sade-ennuste", PrecipitationTestUI.class));
        add(new RouterLink("Kaavion aluevalinta", RangeSelectionTestUI.class));
        add(new RouterLink("Kapean kaavion sadepylväät", CompactBarsTestUI.class));

        add(createBasicSparkLine());
        add(createColoredSparkLine());
        add(createMultiSeriesSparkLine());
        add(createInteractiveSparkLine());
        add(createNoSmoothingSparkLine());
        add(createReferenceLineSparkLine());
        add(createFluidWidthSparkLine());
        add(createForecastSparkLine());
        add(createRainSparkLine());

        add(crosshairInfo);
        crosshairInfo.setId("crosshair-info");
    }

    private SvgSparkLine createForecastSparkLine() {
        SvgSparkLine chart = new SvgSparkLine(700, 140);
        chart.setId("forecast-sparkline");
        Instant start = Instant.parse("2026-03-23T00:00:00Z");
        Instant join = start.plus(3, ChronoUnit.DAYS);
        chart.setXRange(start, start.plus(7, ChronoUnit.DAYS));
        chart.setDayGrid(ZoneOffset.UTC, Locale.ENGLISH);
        chart.addVerticalMarker(join, null, "now");

        var readings = new ArrayList<SvgSparkLine.DataPoint>();
        var forecast = new ArrayList<SvgSparkLine.DataPoint>();
        for (int hour = 0; hour <= 72; hour++) {
            readings.add(SvgSparkLine.DataPoint.of(start.plus(hour, ChronoUnit.HOURS), hour));
        }
        for (int hour = 0; hour <= 96; hour++) {
            forecast.add(SvgSparkLine.DataPoint.of(join.plus(hour, ChronoUnit.HOURS), 72 - hour));
        }
        chart.setData(readings);
        chart.addSeries(forecast, null, SvgSparkLine.LineStyle.DASHED);
        return chart;
    }

    private SvgSparkLine createRainSparkLine() {
        SvgSparkLine chart = new SvgSparkLine(140);
        chart.setWidth("350px");
        chart.setId("rain-sparkline");
        Instant start = Instant.parse("2026-03-23T00:00:00Z");
        Duration bucket = Duration.ofHours(1);
        chart.setXRange(start, start.plus(7, ChronoUnit.DAYS));
        chart.setDayGrid(ZoneOffset.UTC, Locale.ENGLISH);
        chart.addVerticalMarker(start.plus(1, ChronoUnit.DAYS), null, "now");
        chart.setMinScaleMax(1);
        chart.setUnit(" mm");
        chart.setTitle("Precipitation");

        var readings = new ArrayList<SvgSparkLine.DataPoint>();
        var forecast = new ArrayList<SvgSparkLine.DataPoint>();
        var probabilities = new ArrayList<Double>();
        for (int hour = 0; hour < 24; hour++) {
            readings.add(SvgSparkLine.DataPoint.of(start.plus(hour, ChronoUnit.HOURS), 0.18));
        }
        for (int hour = 24; hour < 168; hour++) {
            forecast.add(SvgSparkLine.DataPoint.of(start.plus(hour, ChronoUnit.HOURS), 0.15));
            probabilities.add(hour % 2 == 0 ? 0.2 : 1.0);
        }
        chart.addBarSeries(readings, NamedColor.BLUE, SvgSparkLine.BarStyle.FILLED, bucket);
        chart.addBarSeries(forecast, NamedColor.BLUE, SvgSparkLine.BarStyle.OUTLINED, bucket, probabilities);
        return chart;
    }

    private Div createBasicSparkLine() {
        Div container = new Div();
        container.add(new Paragraph("Basic Sparkline (300x60)"));

        SvgSparkLine sparkLine = new SvgSparkLine(300, 60);
        sparkLine.setData(generateSineWave(50));
        sparkLine.setTitle("Temperature");
        sparkLine.setId("basic-sparkline");
        container.add(sparkLine);
        return container;
    }

    private Div createColoredSparkLine() {
        Div container = new Div();
        container.add(new Paragraph("Colored with Time Scale"));

        SvgSparkLine sparkLine = new SvgSparkLine(400, 80) {{
            setLineColor(new RgbColor(220, 20, 60)); // Crimson
            setData(generateRandomWalk(100));
            setTitle("Stock Price");
            setTimeScale("09:00", "17:00");
        }};

        sparkLine.setId("colored-sparkline");
        container.add(sparkLine);
        return container;
    }

    private Div createMultiSeriesSparkLine() {
        Div container = new Div();
        container.add(new Paragraph("Multi-Series"));

        SvgSparkLine sparkLine = new SvgSparkLine(400, 100) {{
            setLineColor(NamedColor.BLUE);
            setData(generateSineWave(80));
            addSeries(generateCosineWave(80), NamedColor.RED);
            addSeries(generateLinear(80), NamedColor.GREEN);
            setTitle("Multiple Series");
        }};

        sparkLine.setId("multi-series-sparkline");
        container.add(sparkLine);
        return container;
    }

    private Div createInteractiveSparkLine() {
        Div container = new Div();
        container.add(new Paragraph("Interactive with Crosshair"));

        double[] data = generateSineWave(200);
        SvgSparkLine sparkLine = new SvgSparkLine(500, 100) {{
            setLineColor(NamedColor.DARKORANGE);
            setData(data);
            setTitle("Hover/Click to See Values");
            setCrosshairListener(relPos -> {
                // Use relative position to find index in original data
                int index = (int) (relPos * (data.length - 1));
                index = Math.max(0, Math.min(index, data.length - 1));
                double value = data[index];
                crosshairInfo.setText(String.format(
                        "Position: %.1f%%, Index: %d, Value: %.2f",
                        relPos * 100, index, value
                ));
            });
        }};

        sparkLine.setId("interactive-sparkline");
        container.add(sparkLine);
        return container;
    }

    private Div createNoSmoothingSparkLine() {
        Div container = new Div();
        container.add(new Paragraph("No Smoothing, Polyline"));

        SvgSparkLine sparkLine = new SvgSparkLine(300, 60) {{
            setSmoothing(SvgSparkLine.Smoothing.NONE);
            setUseBezierCurve(false);
            setLineColor(NamedColor.PURPLE);
            setData(5, 15, 10, 25, 20, 30, 15, 35, 25, 40);
            setTitle("Raw Data");
        }};

        sparkLine.setId("no-smoothing-sparkline");
        container.add(sparkLine);
        return container;
    }

    private Div createReferenceLineSparkLine() {
        Div container = new Div();
        container.add(new Paragraph("Reference Lines (faint default + explicit color)"));

        SvgSparkLine sparkLine = new SvgSparkLine(400, 80) {{
            setLineColor(NamedColor.STEELBLUE);
            setData(generateSineWave(80));
            setTitle("Chamber temp");
            // Faint default color (line color at 0.5 opacity) with a label
            addReferenceLine(50, "avg 50");
            // Reference line with an explicit color (target out of data range)
            addReferenceLine(110, NamedColor.RED);
        }};

        sparkLine.setId("reference-line-sparkline");
        container.add(sparkLine);
        return container;
    }

    private Div createFluidWidthSparkLine() {
        Div container = new Div();
        container.setWidthFull();
        container.add(new Paragraph("Fluid Width (100%)"));

        SvgSparkLine sparkLine = new SvgSparkLine(80) {{
            setLineColor(NamedColor.TEAL);
            setData(generateRandomWalk(150));
            setTitle("Full Width Chart");
            setTimeScale("Jan", "Dec");
        }};

        sparkLine.setId("fluid-sparkline");
        container.add(sparkLine);
        return container;
    }

    private double[] generateSineWave(int points) {
        double[] data = new double[points];
        for (int i = 0; i < points; i++) {
            data[i] = Math.sin(i * 0.15) * 40 + 50;
        }
        return data;
    }

    private double[] generateCosineWave(int points) {
        double[] data = new double[points];
        for (int i = 0; i < points; i++) {
            data[i] = Math.cos(i * 0.15) * 35 + 50;
        }
        return data;
    }

    private double[] generateLinear(int points) {
        double[] data = new double[points];
        for (int i = 0; i < points; i++) {
            data[i] = (double) i / points * 60 + 20;
        }
        return data;
    }

    private double[] generateRandomWalk(int points) {
        double[] data = new double[points];
        data[0] = 50;
        for (int i = 1; i < points; i++) {
            data[i] = data[i - 1] + (Math.random() - 0.5) * 10;
            data[i] = Math.max(0, Math.min(100, data[i]));
        }
        return data;
    }

}
