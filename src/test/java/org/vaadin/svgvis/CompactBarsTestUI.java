package org.vaadin.svgvis;

import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import in.virit.color.RgbColor;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.IntStream;

@Route("compact-bars")
@PageTitle("Kapean kaavion sadepylväät")
public class CompactBarsTestUI extends VerticalLayout {

    private static final Instant START = Instant.parse("2026-12-15T00:00:00Z");
    private static final RgbColor RAIN_COLOR = new RgbColor(44, 110, 171);
    private static final double[] RAIN = {
            0.2, 0.2, 0.3, 0.5, 0.5, 0.4, 0.3, 0.2, 0.4, 0.7, 0.9, 0.9,
            1.0, 0.8, 0.5, 0.4, 0.4, 0.6, 0.7, 0.6, 0.2, 0.3, 0.3, 0.2
    };

    public CompactBarsTestUI() {
        setMaxWidth("26rem");
        List<SvgSparkLine.DataPoint> hours = IntStream.range(0, RAIN.length)
                .mapToObj(hour -> SvgSparkLine.DataPoint.of(START.plus(hour, ChronoUnit.HOURS), RAIN[hour]))
                .toList();

        add(new H2("24 tunnin sadepylväät"));
        add(new H3("Täytetyt · 108 px"), chart("compact-filled", 108, SvgSparkLine.BarStyle.FILLED, hours));
        add(new H3("Reunustetut · 108 px"), chart("compact-outlined", 108, SvgSparkLine.BarStyle.OUTLINED, hours));
        add(new H3("Täytetyt · 320 px"), chart("spaced-filled", 320, SvgSparkLine.BarStyle.FILLED, hours));
        add(new H3("Aikaikkuna 00.30–23.30"), betweenHours(hours));
    }

    private SvgSparkLine betweenHours(List<SvgSparkLine.DataPoint> hours) {
        Instant midday = START.plus(12, ChronoUnit.HOURS);
        Instant end = START.plus(23, ChronoUnit.HOURS).plus(30, ChronoUnit.MINUTES);
        SvgSparkLine chart = new SvgSparkLine(320, 104);
        chart.setMaxWidth("100%");
        chart.setId("edge-buckets");
        chart.setXRange(START.plus(30, ChronoUnit.MINUTES), end);
        chart.setData(new Instant[]{midday, end}, new double[]{0.4, 0.7});
        chart.setUnit(" mm");
        chart.setTimeScale("00.30", "23.30");
        chart.addVerticalMarker(midday, null, "12.00");
        chart.addBarSeries(hours, RAIN_COLOR, SvgSparkLine.BarStyle.OUTLINED, Duration.ofHours(1));
        return chart;
    }

    private SvgSparkLine chart(String id, int width, SvgSparkLine.BarStyle style, List<SvgSparkLine.DataPoint> hours) {
        SvgSparkLine chart = new SvgSparkLine(104);
        chart.setWidth(width + "px");
        chart.setMaxWidth("100%");
        chart.setId(id);
        chart.setXRange(START, START.plus(1, ChronoUnit.DAYS));
        chart.setUnit(" mm");
        chart.setTimeScale("00.00", "24.00");
        chart.addBarSeries(hours, RAIN_COLOR, style, Duration.ofHours(1));
        return chart;
    }
}
