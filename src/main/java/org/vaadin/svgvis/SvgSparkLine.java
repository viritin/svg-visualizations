package org.vaadin.svgvis;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.dom.DomEvent;
import com.vaadin.flow.component.DetachEvent;
import in.virit.color.Color;
import org.vaadin.firitin.components.VSvg;
import org.vaadin.firitin.element.svg.LineElement;
import org.vaadin.firitin.element.svg.PathElement;
import org.vaadin.firitin.element.svg.SvgGraphicsElement;
import org.vaadin.firitin.element.svg.TSpanElement;
import org.vaadin.firitin.element.svg.TextElement;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.function.Consumer;
import java.util.function.DoubleUnaryOperator;

/**
 * A lightweight SVG-based sparkline/line chart component.
 * Supports multiple data series, smoothing algorithms, and interactive crosshair.
 * <p>
 * Changes are drawn by themselves before the next response to the browser, so
 * there is no need to call {@link #draw()}. The data is dropped after drawing to
 * save session memory, so settings changed later, such as the title, show with
 * the next data. Without an explicit color everything
 * is drawn in {@code currentColor}, following the page's theme, with the grid
 * and axis labels fainter than the data. The parts carry stable class names for
 * page CSS: {@code sparkline-line} (the primary series), {@code sparkline-series}
 * (additional series), {@code sparkline-grid}, {@code sparkline-reference},
 * {@code sparkline-gap} (the dashed bridge over a gap in the data, see
 * {@link #setShowGaps(boolean)}), {@code sparkline-label} (with
 * {@code sparkline-line-label} or {@code sparkline-series-label} on the scale
 * labels), {@code sparkline-title} and {@code sparkline-crosshair}. Additional
 * series and their scale labels are also numbered in the order they were added,
 * from 2 as the primary series is the first ({@code sparkline-series-2},
 * {@code sparkline-series-label-2}, ...), so page CSS can colour each. Bar series
 * use {@code sparkline-bars} and the same numbering ({@code sparkline-bars-2}, ...).
 * In compact charts, neighbouring filled bars share a one-pixel divider when there is room.
 * Set {@code --sparkline-bar-separator-color} to customise its colour.
 */
public class SvgSparkLine extends VSvg {
    private final int height;
    private final int viewBoxWidth;
    private static final int fontSize = 10;
    private static final double RDP_EPSILON_BASE = 1.0;
    private final double rdpEpsilon;

    private List<DataPoint> dataPoints = new ArrayList<>();
    private Double fixedXMin = null;
    private Double fixedXMax = null;
    private boolean timeRange;
    private TimeAxis drawnTimeAxis;
    private ZoneId dayGridZone;
    private Locale dayGridLocale;
    private final List<VerticalMarker> verticalMarkers = new ArrayList<>();
    /** Null draws in currentColor, i.e. whatever colour the page gives the text around it. */
    private Color lineColor;
    private Color labelColor;
    private LineStyle lineStyle = LineStyle.SOLID;
    private double minScaleMax;
    private List<Series> additionalSeries = new ArrayList<>();
    private final List<ReferenceLine> referenceLines = new ArrayList<>();

    /**
     * Opacity used for the faint default color of reference lines.
     */
    private static final double REFERENCE_LINE_OPACITY = 0.5;
    private static final double GRID_OPACITY = 0.25;
    private static final double AXIS_LABEL_OPACITY = 0.7;
    private static final double DATA_STROKE_WIDTH = 1.5;

    private boolean dirty = true;
    private boolean drawScheduled;
    /** The drawn data was dropped to save memory; only new data can be drawn again. */
    private boolean dataDropped;

    /**
     * Represents a data point with x position and y value.
     */
    public record DataPoint(double x, double y) implements java.io.Serializable {
        public static DataPoint of(Instant timestamp, double value) {
            return new DataPoint(timestamp.toEpochMilli(), value);
        }

        public static DataPoint of(double x, double y) {
            return new DataPoint(x, y);
        }
    }

    /**
     * Smoothing algorithm options for the sparkline data.
     */
    public enum Smoothing {
        /** Every point as it is. */
        NONE,
        /** Ramer–Douglas–Peucker: drops points that the line would pass anyway. */
        RDP,
        /**
         * The default: averages of about 50 buckets, which smooths sensor noise
         * into a calm curve while keeping the first and last readings as they are.
         */
        MOVING_AVERAGE,
        /**
         * Largest-Triangle-Three-Buckets: keeps about 150 of the actual readings
         * that best preserve the shape, peaks included, and always the first and
         * the last. Faithful to every spike, so noisy data looks jagged; for
         * clean data where peaks matter.
         */
        LTTB
    }

    private Smoothing smoothing = Smoothing.MOVING_AVERAGE;
    private static final int TARGET_POINTS = 50;
    /** Points LTTB keeps: a few pixels apart on a card-wide chart. */
    private static final int LTTB_POINTS = 150;
    private static final double GAP_OPACITY = 0.4;
    private boolean useBezierCurve = true;

    /** Stroke pattern for a data series. */
    public enum LineStyle {
        SOLID, DASHED, DOTTED
    }

    /** Appearance of a column. */
    public enum BarStyle {
        FILLED, OUTLINED
    }

    private interface Series extends java.io.Serializable {
        List<DataPoint> data();
        Color color();
        boolean ownScale();
        String unit();
    }

    private record BarSeries(List<DataPoint> data, Color color, boolean ownScale, String unit,
                             BarStyle style, double bucketMillis, List<Double> opacities) implements Series {
    }

    /** Represents an additional line series. */
    public record DataSeries(List<DataPoint> data, Color color, boolean ownScale, String unit,
                             LineStyle lineStyle) implements Series {
        public DataSeries {
            // Records serialized before line styles were added have no style.
            if (lineStyle == null) {
                lineStyle = LineStyle.SOLID;
            }
        }

        public DataSeries(List<DataPoint> data, Color color, boolean ownScale, String unit) {
            this(data, color, ownScale, unit, LineStyle.SOLID);
        }

        /** A series drawn against the primary series' scale. */
        public DataSeries(List<DataPoint> data, Color color) {
            this(data, color, false, null);
        }
    }

    /**
     * A fixed horizontal reference line at a given y value (e.g. a target temperature).
     * A {@code null} color means the line is rendered with the faint default color
     * (the current line color at {@link #REFERENCE_LINE_OPACITY} opacity). A {@code null}
     * label means no text is drawn next to the line.
     */
    public record ReferenceLine(double value, Color color, String label) implements java.io.Serializable {}

    private record TimeAxis(double start, double end) implements java.io.Serializable {
        double span() {
            return end - start;
        }

        double fraction(double millis) {
            return (millis - start) / span();
        }

        boolean overlaps(double bucketStart, double bucketWidth) {
            return Double.isFinite(bucketStart) && bucketStart < end && bucketStart - start > -bucketWidth;
        }
    }

    private record VerticalMarker(long epochMillis, Color color, String label) implements java.io.Serializable {}

    private String title;
    private String unit;
    private boolean showGaps;
    private String timeScaleStart;
    private String timeScaleEnd;
    private Consumer<Double> crosshairListener;
    private LineElement crosshairLine;
    private boolean crosshairEnabled = false;
    /** The server side crosshair listeners are registered once, however often this is attached. */
    private boolean pointerEventsRegistered;
    private Consumer<RangeSelection> rangeSelectionListener;
    private Runnable rangeSelectionClearListener;

    /** A selected interval on the displayed x-axis, from left to right in [0, 1]. */
    public record RangeSelection(double startX, double endX) implements java.io.Serializable {
        public RangeSelection {
            if (!(0 <= startX && startX < endX && endX <= 1)) {
                throw new IllegalArgumentException("Expected 0 <= startX < endX <= 1");
            }
        }
    }

    /**
     * Creates a sparkline with fixed pixel dimensions.
     */
    public SvgSparkLine(int width, int height) {
        this.viewBoxWidth = width;
        this.height = height - 3 * fontSize;
        this.rdpEpsilon = Math.max(RDP_EPSILON_BASE, width / 100.0);
        int totalHeight = this.height + 3 * fontSize;
        getElement().setAttribute("viewBox", "0 0 %d %d".formatted(width, totalHeight));
        getElement().setAttribute("preserveAspectRatio", "none");
        withSize(width + "px", totalHeight + "px");
    }

    /**
     * Creates a sparkline that fills available width (100%) with fixed height.
     */
    public SvgSparkLine(int height) {
        this.viewBoxWidth = 1000;
        this.height = height - 3 * fontSize;
        this.rdpEpsilon = 1.0;
        int totalHeight = this.height + 3 * fontSize;
        getElement().setAttribute("viewBox", "0 0 %d %d".formatted(viewBoxWidth, totalHeight));
        getElement().setAttribute("preserveAspectRatio", "none");
        setWidth("100%");
        setHeight(totalHeight + "px");
    }

    /**
     * Sets data from a list of DataPoints.
     * X positions will be normalized to 0.0-1.0 range.
     */
    public void setData(List<DataPoint> points) {
        this.dataPoints = normalizeDataPoints(points);
        this.additionalSeries = new ArrayList<>();
        dataDropped = false;
        changed();
    }

    /**
     * Sets evenly distributed data (backward compatible).
     * Points are distributed uniformly across the x-axis using index as x.
     */
    public void setData(double... values) {
        List<DataPoint> points = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            points.add(new DataPoint(i, values[i]));
        }
        this.dataPoints = normalizeDataPoints(points);
        this.additionalSeries = new ArrayList<>();
        dataDropped = false;
        changed();
    }

    /**
     * Sets data with explicit x positions.
     */
    public void setData(double[] xPositions, double[] values) {
        if (xPositions.length != values.length) {
            throw new IllegalArgumentException("xPositions and values must have the same length");
        }
        List<DataPoint> points = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            points.add(new DataPoint(xPositions[i], values[i]));
        }
        this.dataPoints = normalizeDataPoints(points);
        this.additionalSeries = new ArrayList<>();
        dataDropped = false;
        changed();
    }

    /**
     * Sets data with timestamps as x positions.
     */
    public void setData(Instant[] timestamps, double[] values) {
        if (timestamps.length != values.length) {
            throw new IllegalArgumentException("timestamps and values must have the same length");
        }
        List<DataPoint> points = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            points.add(DataPoint.of(timestamps[i], values[i]));
        }
        this.dataPoints = normalizeDataPoints(points);
        this.additionalSeries = new ArrayList<>();
        dataDropped = false;
        changed();
    }

    /**
     * Normalizes x positions to 0.0-1.0 range.
     * Uses fixed x range if set, otherwise auto-fits to data range.
     */
    private List<DataPoint> normalizeDataPoints(List<DataPoint> points) {
        if (points.isEmpty()) {
            return new ArrayList<>();
        }

        double minX, maxX;
        if (fixedXMin != null && fixedXMax != null) {
            // Use fixed range
            minX = fixedXMin;
            maxX = fixedXMax;
        } else {
            // Auto-fit to data range
            minX = points.getFirst().x();
            maxX = points.getLast().x();
        }

        double range = maxX - minX;

        if (range == 0) {
            // All same x position or invalid range, distribute evenly
            List<DataPoint> normalized = new ArrayList<>(points.size());
            for (int i = 0; i < points.size(); i++) {
                double x = points.size() > 1 ? (double) i / (points.size() - 1) : 0.0;
                normalized.add(new DataPoint(x, points.get(i).y()));
            }
            return normalized;
        }

        List<DataPoint> normalized = new ArrayList<>(points.size());
        for (DataPoint p : points) {
            normalized.add(new DataPoint((p.x() - minX) / range, p.y()));
        }
        return normalized;
    }

    /**
     * Adds an additional data series to be drawn with a different color.
     */
    public void addSeries(List<DataPoint> data, Color color) {
        addSeries(data, color, LineStyle.SOLID);
    }

    /** Adds a series sharing the primary scale, with the given stroke pattern. */
    public void addSeries(List<DataPoint> data, Color color, LineStyle lineStyle) {
        addSeries(data, color, false, null, lineStyle);
    }

    /**
     * Adds a series drawn against a scale of its own, for a second quantity in
     * other units, e.g. air pressure next to humidity. Its min and max are
     * labelled at the right edge, in the series' colour and with its unit, while
     * the primary series' scale stays at the left. Several such series share the
     * right edge, their labels side by side in the order they were added.
     *
     * @param data  the points, with the same kind of x as the primary series
     * @param color the colour of the line and its labels, or null for currentColor
     *              (then style it with the {@code sparkline-series} and
     *              {@code sparkline-series-label} classes)
     * @param unit  appended to the scale labels as is (include the space if you
     *              want one), or null for none
     */
    public void addSeriesWithOwnScale(List<DataPoint> data, Color color, String unit) {
        addSeriesWithOwnScale(data, color, unit, LineStyle.SOLID);
    }

    /** Adds a series with its own scale and the given stroke pattern. */
    public void addSeriesWithOwnScale(List<DataPoint> data, Color color, String unit, LineStyle lineStyle) {
        addSeries(data, color, true, unit, lineStyle);
    }

    private void addSeries(List<DataPoint> data, Color color, boolean ownScale, String unit, LineStyle lineStyle) {
        addSeries(new DataSeries(normalizeDataPoints(data), color, ownScale, unit, lineStyle));
    }

    private void addSeries(Series series) {
        additionalSeries.add(series);
        if (!series.data().isEmpty()) {
            dataDropped = false;
        }
        changed();
    }

    /**
     * Adds an additional data series (legacy API).
     */
    public void addSeries(double[] values, Color color) {
        List<DataPoint> points = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            points.add(new DataPoint(i, values[i]));
        }
        addSeries(points, color);
    }

    /**
     * Adds columns to the shared scale. Each point starts a bucket of the given
     * duration. Use timestamped points and set a time range with
     * {@link #setXRange(Instant, Instant)}. Missing (NaN) and non-positive values
     * leave empty buckets. The shared scale starts at zero when it has columns.
     * Use a separate scale for lines with negative values.
     */
    public void addBarSeries(List<DataPoint> points, Color color, BarStyle style, Duration bucket) {
        addBarSeries(points, color, style, bucket, List.of());
    }

    /**
     * Adds columns with one opacity in [0, 1] per point. An empty list uses
     * full opacity for every column.
     */
    public void addBarSeries(List<DataPoint> points, Color color, BarStyle style, Duration bucket,
                             List<Double> opacities) {
        addBars(points, color, style, bucket, false, null, opacities);
    }

    /** Adds columns with a zero-based scale labelled at the right edge. */
    public void addBarSeriesWithOwnScale(List<DataPoint> points, Color color, BarStyle style, Duration bucket,
                                         String unit) {
        addBarSeriesWithOwnScale(points, color, style, bucket, unit, List.of());
    }

    /** Adds columns with their own scale and optional per-point opacities in [0, 1]. */
    public void addBarSeriesWithOwnScale(List<DataPoint> points, Color color, BarStyle style, Duration bucket,
                                         String unit, List<Double> opacities) {
        addBars(points, color, style, bucket, true, unit, opacities);
    }

    private void addBars(List<DataPoint> points, Color color, BarStyle style, Duration bucket,
                         boolean ownScale, String unit, List<Double> opacities) {
        double bucketMillis = bucket.getSeconds() * 1000.0 + bucket.getNano() / 1_000_000.0;
        if (bucketMillis <= 0) {
            throw new IllegalArgumentException("The bucket duration must be positive");
        }
        if (!opacities.isEmpty() && (opacities.size() != points.size()
                || opacities.stream().anyMatch(opacity -> opacity == null || !Double.isFinite(opacity)
                        || opacity < 0 || opacity > 1))) {
            throw new IllegalArgumentException("Supply an opacity in [0, 1] for every point");
        }
        addSeries(new BarSeries(List.copyOf(points), color, ownScale, unit, Objects.requireNonNull(style),
                bucketMillis, List.copyOf(opacities)));
    }

    /**
     * Sets a floor for the upper limit of every scale containing bars.
     * Use zero to auto-scale to the highest value. A dry scale with no
     * floor is shown from zero to one.
     */
    public void setMinScaleMax(double minScaleMax) {
        if (!Double.isFinite(minScaleMax) || minScaleMax < 0) {
            throw new IllegalArgumentException("The minimum scale maximum must be finite and non-negative");
        }
        this.minScaleMax = minScaleMax;
        changed();
    }

    /**
     * Adds a fixed horizontal reference line at the given y value (e.g. a target
     * temperature) using the faint default color: the current line color at
     * {@value #REFERENCE_LINE_OPACITY} opacity. The reference line expands the
     * y-axis scale when needed so that it is always visible.
     * <p>
     * Reference lines are persistent configuration and are not cleared by
     * {@link #draw()} (unlike data series). Use {@link #clearReferenceLines()}
     * to remove them.
     *
     * @param value the y value where the line is drawn
     */
    public void addReferenceLine(double value) {
        referenceLines.add(new ReferenceLine(value, null, null));
        changed();
    }

    /**
     * Adds a fixed horizontal reference line at the given y value using the faint
     * default color, with a text label (e.g. a target reading) drawn at the right
     * edge next to the line.
     *
     * @param value the y value where the line is drawn
     * @param label the text drawn next to the line, or {@code null} for none
     */
    public void addReferenceLine(double value, String label) {
        referenceLines.add(new ReferenceLine(value, null, label));
        changed();
    }

    /**
     * Adds a fixed horizontal reference line at the given y value with an explicit
     * color. The reference line expands the y-axis scale when needed so that it is
     * always visible.
     *
     * @param value the y value where the line is drawn
     * @param color the stroke color of the line
     */
    public void addReferenceLine(double value, Color color) {
        referenceLines.add(new ReferenceLine(value, color, null));
        changed();
    }

    /**
     * Adds a fixed horizontal reference line at the given y value with an explicit
     * color and a text label (e.g. a target reading) drawn at the right edge next
     * to the line.
     *
     * @param value the y value where the line is drawn
     * @param color the stroke color of the line and label
     * @param label the text drawn next to the line, or {@code null} for none
     */
    public void addReferenceLine(double value, Color color, String label) {
        referenceLines.add(new ReferenceLine(value, color, label));
        changed();
    }

    /**
     * Removes all reference lines.
     */
    public void clearReferenceLines() {
        referenceLines.clear();
        changed();
    }

    public void setLineColor(Color lineColor) {
        this.lineColor = lineColor;
        changed();
    }

    public Color getLineColor() {
        return lineColor;
    }

    /**
     * Sets the colour of the title, shared scale, time labels and grid.
     * With {@code null} (the default) they follow the primary line colour,
     * or {@code currentColor} if that is also unset.
     */
    public void setLabelColor(Color labelColor) {
        this.labelColor = labelColor;
        changed();
    }

    /**
     * Sets the primary series' stroke pattern. Dashed and dotted paths carry
     * the classes {@code sparkline-dashed} and {@code sparkline-dotted}.
     */
    public void setLineStyle(LineStyle lineStyle) {
        this.lineStyle = Objects.requireNonNull(lineStyle);
        changed();
    }

    /**
     * Breaks the curve where the data has a gap, an interval more than five
     * times those around it, and bridges it with a faint dashed line
     * ({@code sparkline-gap}) instead of a smooth curve that claims readings that
     * were never taken. Off by default: finding the gaps goes over all the raw
     * data on every drawing, a few milliseconds per million readings.
     */
    public void setShowGaps(boolean showGaps) {
        this.showGaps = showGaps;
        changed();
    }

    public boolean isShowGaps() {
        return showGaps;
    }

    /**
     * A unit appended to the primary scale's min and max labels as is, e.g.
     * {@code " °C"} (include the space if you want one), or null for none.
     */
    public void setUnit(String unit) {
        this.unit = unit;
        changed();
    }

    public void setTitle(String title) {
        this.title = title;
        changed();
    }

    public String getTitle() {
        return title;
    }

    public void setSmoothing(Smoothing smoothing) {
        this.smoothing = smoothing;
        changed();
    }

    public void setUseBezierCurve(boolean useBezier) {
        this.useBezierCurve = useBezier;
        changed();
    }

    public boolean isUseBezierCurve() {
        return useBezierCurve;
    }

    public Smoothing getSmoothing() {
        return smoothing;
    }

    public int getViewBoxWidth() {
        return viewBoxWidth;
    }

    public void setTimeScale(String start, String end) {
        this.timeScaleStart = start;
        this.timeScaleEnd = end;
        changed();
    }

    /**
     * Adds a persistent vertical marker to the time axis. Markers are drawn
     * inside the displayed time range set with {@link #setXRange(Instant, Instant)}.
     * Use {@code null} for the grid colour or to omit the label.
     */
    public void addVerticalMarker(Instant time, Color color, String label) {
        verticalMarkers.add(new VerticalMarker(time.toEpochMilli(), color, label));
        changed();
    }

    /** Removes all vertical markers. */
    public void clearVerticalMarkers() {
        verticalMarkers.clear();
        changed();
    }

    /**
     * Shows local midnight lines and weekday abbreviations on the time axis.
     * Requires {@link #setXRange(Instant, Instant)}. Pass a null zone to turn
     * the grid off. Labels are only visible where they fit.
     */
    public void setDayGrid(ZoneId zone, Locale locale) {
        dayGridLocale = zone != null ? Objects.requireNonNull(locale) : null;
        dayGridZone = zone;
        changed();
    }

    /**
     * Sets a fixed x-axis range. Data points outside this range will still be rendered
     * but may appear beyond the graph boundaries.
     * Set the range before supplying data. With a fixed range, successive series
     * that share an x coordinate align on the same axis.
     * @param min minimum x value (left edge of graph)
     * @param max maximum x value (right edge of graph)
     */
    public void setXRange(double min, double max) {
        this.fixedXMin = min;
        this.fixedXMax = max;
        this.timeRange = false;
    }

    /**
     * Sets the requested x-axis range using timestamps. Call this before supplying
     * data to align all series on the same time axis. When a bar bucket overlaps
     * an edge of the range, the displayed axis expands to include that entire bucket.
     * @param start inclusive start of the requested range
     * @param end exclusive end of the requested range for bar buckets
     */
    public void setXRange(Instant start, Instant end) {
        this.fixedXMin = (double) start.toEpochMilli();
        this.fixedXMax = (double) end.toEpochMilli();
        this.timeRange = true;
    }

    /**
     * Clears the fixed x-axis range, reverting to auto-fit behavior.
     */
    public void clearXRange() {
        this.fixedXMin = null;
        this.fixedXMax = null;
        this.timeRange = false;
    }

    public void setCrosshairListener(Consumer<Double> listener) {
        this.crosshairListener = listener;
        this.crosshairEnabled = listener != null;
        setInteractionAttribute("data-crosshair", crosshairEnabled);
        changed();
        if (crosshairEnabled && isAttached()) {
            setupPointerEvents();
        }
    }

    /**
     * Enables horizontal drag selection. The callback receives the ordered ends
     * of the interval when the user releases the pointer. The browser displays
     * the selection as the user drags and handles vertical touch scrolling.
     * An end inside a bar bucket snaps outwards to its boundary, including
     * buckets with zero values. A click or tap clears the selection.
     * Pass null to disable selection. On a time chart, use {@link #getTimeAt(double)}
     * to translate the positions into timestamps.
     */
    public void setRangeSelectionListener(Consumer<RangeSelection> listener) {
        this.rangeSelectionListener = listener;
        setInteractionAttribute("data-range-selection", listener != null);
        var style = getElement().getStyle();
        if (listener == null) {
            style.remove("user-select");
            style.remove("-webkit-user-select");
        } else {
            style.set("user-select", "none");
            style.set("-webkit-user-select", "none");
        }
        if (isAttached()) {
            if (listener == null) {
                getElement().executeJs("this._resetRangeSelection?.()");
            } else {
                setupPointerEvents();
            }
        }
    }

    /** Sets the callback for clearing a visible selection with a click or tap. */
    public void setRangeSelectionClearListener(Runnable listener) {
        this.rangeSelectionClearListener = listener;
    }

    private void setInteractionAttribute(String name, boolean enabled) {
        if (enabled) {
            getElement().setAttribute(name, "");
        } else {
            getElement().removeAttribute(name);
        }
    }

    /**
     * Resolves a relative x position (for example from {@link #setCrosshairListener})
     * against the last drawn time axis, including any extension for edge buckets.
     * Returns empty when no time axis has been drawn.
     *
     * @param relativeX position from zero at the left edge to one at the right edge
     */
    public Optional<Instant> getTimeAt(double relativeX) {
        if (!(relativeX >= 0 && relativeX <= 1)) {
            throw new IllegalArgumentException("The relative x position must be in [0, 1]");
        }
        if (drawnTimeAxis == null) {
            return Optional.empty();
        }
        return Optional.of(Instant.ofEpochMilli(Math.round(drawnTimeAxis.start() + relativeX * drawnTimeAxis.span())));
    }

    /**
     * Draws the chart before the next response to the browser, once however many
     * changes come before it. Detached, it is drawn when attached.
     */
    private void changed() {
        dirty = true;
        if (!drawScheduled) {
            getUI().ifPresent(ui -> {
                drawScheduled = true;
                ui.beforeClientResponse(this, context -> {
                    drawScheduled = false;
                    drawIfPossible();
                });
            });
        }
    }

    /**
     * Draws pending changes, unless the data they would be drawn with is gone:
     * a setting changed after drawing (a title, say) would otherwise wipe the
     * chart. Such a change shows with the next data.
     */
    private void drawIfPossible() {
        if (dirty && !dataDropped) {
            draw();
        }
    }

    @Override
    protected void onAttach(AttachEvent attachEvent) {
        super.onAttach(attachEvent);
        // The drawn elements survive a detach; the data does not (draw() drops it),
        // so drawing again on every attach wiped a chart that was moved or re-shown
        drawIfPossible();
        if (crosshairEnabled || rangeSelectionListener != null) {
            setupPointerEvents();
        }
        setupTextScaling();
    }

    @Override
    protected void onDetach(DetachEvent detachEvent) {
        super.onDetach(detachEvent);
        // A draw scheduled for a response that no longer includes this chart never runs
        drawScheduled = false;
    }

    private void setupTextScaling() {
        getElement().executeJs("""
            const svg = this;
            const viewBoxWidth = %d;
            const viewBoxHeight = %d;
            svg._stopLayoutObservers?.();

            function updateBars(scaleX) {
                const groups = Array.from(svg.querySelectorAll('.sparkline-bars'), group => {
                    const width = Number(group.getAttribute('data-bucket-width'));
                    const baseline = Number(group.getAttribute('data-bar-baseline'));
                    const outlined = group.getAttribute('data-bar-style') === 'OUTLINED';
                    const bucketPixels = width * scaleX;
                    const gapPixels = Math.max(bucketPixels * 0.1, 1);
                    // Opposing outlines eat into the gap by one stroke width in total.
                    const outlineWidth = outlined ? (parseFloat(getComputedStyle(group).strokeWidth) || 0) : 0;
                    const compact = bucketPixels <= 5 || (outlined && gapPixels - outlineWidth < 1);
                    const hasRoomForDivider = bucketPixels >= 2;
                    const inset = compact ? 0 : gapPixels / scaleX / 2;
                    const strokeWidth = outlined && compact && hasRoomForDivider ? 1 : outlineWidth;
                    const edgeInset = Math.min(width, strokeWidth / scaleX) / 2;
                    const paths = Array.from(group.querySelectorAll('path[data-bar-points]'), path => {
                        const points = path.getAttribute('data-bar-points').split(',').map(Number);
                        const bars = [];
                        for (let i = 0; i < points.length; i += 2) {
                            let left = Math.max(edgeInset, points[i] + inset);
                            let right = Math.min(viewBoxWidth - edgeInset, points[i] + width - inset);
                            if (compact) {
                                // A bucket end and the following start can differ by floating-point noise.
                                left = Math.round(left * 1e6) / 1e6;
                                right = Math.round(right * 1e6) / 1e6;
                            }
                            if (left < right) bars.push({left, right, top: points[i + 1]});
                        }
                        return {path, bars};
                    });
                    return {group, baseline, outlined, compact, hasRoomForDivider, paths};
                });

                const compactEnds = new Map();
                for (const {outlined, compact, hasRoomForDivider, paths} of groups) {
                    if (!compact) continue;
                    for (const {bars} of paths) {
                        for (const bar of bars) {
                            compactEnds.set(bar.right, {top: bar.top, outlined, hasRoomForDivider});
                        }
                    }
                }

                let separators = '';
                for (const {baseline, outlined, compact, hasRoomForDivider, paths} of groups) {
                    for (const {path, bars} of paths) {
                        let d = '';
                        for (const {left, right, top} of bars) {
                            const previous = compact ? compactEnds.get(left) : undefined;
                            const box = 'M' + left + ' ' + top + 'H' + right + 'V' + baseline + 'H' + left;
                            if (outlined && previous?.outlined) {
                                // Keep one shared outline. Add the exposed edge if this bar is taller.
                                d += box;
                                if (top < previous.top) d += 'M' + left + ' ' + top + 'V' + previous.top;
                            } else {
                                d += box + 'Z';
                            }
                            if (!outlined && hasRoomForDivider && previous?.hasRoomForDivider && !previous.outlined) {
                                separators += 'M' + left + ' ' + Math.max(top, previous.top) + 'V' + baseline;
                            }
                        }
                        path.setAttribute('d', d);
                        if (outlined) {
                            if (compact && hasRoomForDivider) {
                                path.setAttribute('stroke-width', '1');
                                path.setAttribute('shape-rendering', 'crispEdges');
                            } else {
                                path.removeAttribute('stroke-width');
                                path.removeAttribute('shape-rendering');
                            }
                        }
                    }
                }

                const lastGroup = groups.at(-1)?.group;
                if (!lastGroup) return;
                let divider = lastGroup.querySelector('.sparkline-bar-separators');
                if (!separators) {
                    divider?.remove();
                    return;
                }
                if (!divider) {
                    divider = document.createElementNS(svg.namespaceURI, 'path');
                    divider.setAttribute('class', 'sparkline-bar-separators');
                    divider.setAttribute('fill', 'none');
                    divider.setAttribute('stroke', 'var(--sparkline-bar-separator-color, Canvas)');
                    divider.setAttribute('stroke-width', '1');
                    divider.setAttribute('vector-effect', 'non-scaling-stroke');
                    divider.setAttribute('shape-rendering', 'crispEdges');
                    divider.setAttribute('pointer-events', 'none');
                    lastGroup.appendChild(divider);
                }
                divider.setAttribute('d', separators);
            }

            function updateTextScale() {
                const rect = svg.getBoundingClientRect();
                if (rect.width === 0 || rect.height === 0) return;

                const scaleX = rect.width / viewBoxWidth;
                const scaleY = rect.height / viewBoxHeight;
                const inverseScaleX = scaleY / scaleX;

                svg.querySelectorAll('text').forEach(text => {
                    const x = text.getAttribute('x') || 0;
                    text.style.transformOrigin = x + 'px center';
                    text.style.transform = 'scaleX(' + inverseScaleX + ')';
                });
                updateBars(scaleX);

                const edgeLabels = Array.from(svg.querySelectorAll('.sparkline-time-label'),
                    label => label.getBoundingClientRect());
                svg.querySelectorAll('.sparkline-day-label').forEach(label => {
                    const bounds = label.getBoundingClientRect();
                    const dayWidth = Number(label.getAttribute('data-day-width')) * scaleX;
                    const fits = bounds.width + 4 <= dayWidth && edgeLabels.every(edge =>
                        bounds.right + 4 <= edge.left || bounds.left >= edge.right + 4);
                    label.style.visibility = fits ? 'visible' : 'hidden';
                });
            }

            let frame;
            function scheduleLayout() {
                if (frame !== undefined) return;
                frame = requestAnimationFrame(() => {
                    frame = undefined;
                    if (svg.isConnected) updateTextScale();
                });
            }

            const resizeObserver = new ResizeObserver(scheduleLayout);
            const mutationObserver = new MutationObserver(records => {
                if (!svg.isConnected) {
                    stopObservers();
                    return;
                }
                if (records.some(record => record.removedNodes.length)) observeAncestors();
                scheduleLayout();
            });
            let ancestors = new Set();
            let transitionListeners;

            function observeAncestors() {
                const current = new Set();
                for (let node = svg; node; node = node.assignedSlot ?? node.parentNode ?? node.host) {
                    current.add(node);
                    if (node.assignedSlot && node.parentNode) current.add(node.parentNode);
                }
                if (current.size === ancestors.size && [...current].every(node => ancestors.has(node))) return;
                ancestors = current;
                mutationObserver.disconnect();
                transitionListeners?.abort();
                transitionListeners = new AbortController();
                const options = {signal: transitionListeners.signal};
                for (const node of ancestors) {
                    if (node instanceof Element) {
                        mutationObserver.observe(node, {
                            attributes: true, attributeFilter: ['class', 'style', 'transform'], childList: node !== svg
                        });
                        node.addEventListener('transitionend', scheduleLayout, options);
                        node.addEventListener('transitioncancel', scheduleLayout, options);
                        node.addEventListener('animationend', scheduleLayout, options);
                    } else {
                        mutationObserver.observe(node, {childList: true});
                    }
                }
            }

            function stopObservers() {
                resizeObserver.disconnect();
                mutationObserver.disconnect();
                transitionListeners?.abort();
                if (frame !== undefined) cancelAnimationFrame(frame);
            }

            // CSS transforms change the visual bounds without notifying the ResizeObserver.
            resizeObserver.observe(svg);
            observeAncestors();
            svg._stopLayoutObservers = stopObservers;
            svg._updateTextScale = scheduleLayout;
            scheduleLayout();
            """.formatted(viewBoxWidth, height + 3 * fontSize));
    }

    /**
     * Shares pointer handling between the crosshair and selection. Native
     * vertical panning may cancel a gesture. A selection starts only after
     * horizontal intent is clear, and its intermediate updates stay local.
     */
    private void setupPointerEvents() {
        getElement().getStyle().set("touch-action", "pan-y");
        getElement().executeJs("""
            const svg = this;
            if (svg._resetRangeSelection) return;
            const viewBoxWidth = $0;
            const plotTop = $1;
            const plotHeight = $2;
            const dragThreshold = 10;
            let gesture = null;
            let suppressClick = false;

            function relPos(event) {
                const rect = svg.getBoundingClientRect();
                return rect.width > 0
                    ? Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width))
                    : 0;
            }

            function crosshair(name, pos) {
                if (!svg.hasAttribute('data-crosshair')) return;
                const line = svg.querySelector('line.sparkline-crosshair');
                if (line) {
                    const x = pos * viewBoxWidth;
                    line.setAttribute('x1', x);
                    line.setAttribute('x2', x);
                    line.setAttribute('visibility', 'visible');
                }
                svg.dispatchEvent(new CustomEvent(name, {detail: pos}));
            }

            function band() {
                return svg.querySelector('rect.sparkline-range-selection');
            }

            function selection(from, to, buckets) {
                const left = Math.min(from, to);
                const right = Math.max(from, to);
                const epsilon = 1e-12;
                let startX = left;
                let endX = right;
                let shortestLeft = Infinity;
                let shortestRight = Infinity;
                for (let i = 0; i < buckets.length; i += 2) {
                    const start = buckets[i];
                    const end = buckets[i + 1];
                    const width = end - start;
                    if (left >= start - epsilon && left < end - epsilon && width < shortestLeft) {
                        startX = start;
                        shortestLeft = width;
                    }
                    if (right > start + epsilon && right <= end + epsilon && width < shortestRight) {
                        endX = end;
                        shortestRight = width;
                    }
                }
                return {startX, endX};
            }

            function showSelection(start, end) {
                let rect = band();
                if (!rect) {
                    rect = document.createElementNS(svg.namespaceURI, 'rect');
                    rect.setAttribute('class', 'sparkline-range-selection');
                    rect.setAttribute('y', plotTop);
                    rect.setAttribute('height', plotHeight);
                    rect.setAttribute('fill', 'currentColor');
                    rect.setAttribute('fill-opacity', '0.18');
                    rect.setAttribute('pointer-events', 'none');
                    svg.appendChild(rect);
                }
                rect.setAttribute('x', Math.min(start, end) * viewBoxWidth);
                rect.setAttribute('width', Math.abs(end - start) * viewBoxWidth);
            }

            function cancelGesture() {
                if (!gesture) return;
                const {id, mode} = gesture;
                gesture = null;
                if (mode === 'range') band()?.remove();
                if (svg.hasPointerCapture(id)) svg.releasePointerCapture(id);
                suppressClick = true;
            }

            svg._resetRangeSelection = () => {
                if (gesture?.selectable) cancelGesture();
                band()?.remove();
            };

            svg.addEventListener('pointerdown', event => {
                if (!event.isPrimary || event.button !== 0) return;
                suppressClick = false;
                const selectable = svg.hasAttribute('data-range-selection');
                if (!selectable && (event.pointerType === 'mouse' || !svg.hasAttribute('data-crosshair'))) return;
                const boundaries = selectable ? svg.getAttribute('data-range-buckets') : null;
                gesture = {id: event.pointerId, x: event.clientX, y: event.clientY,
                    start: relPos(event), selectable, mode: 'pending',
                    buckets: boundaries ? boundaries.split(',').map(Number) : []};
            });

            svg.addEventListener('pointermove', event => {
                if (!event.isPrimary) return;
                if (!gesture) {
                    if (event.pointerType === 'mouse') crosshair('svgvis-crosshair-move', relPos(event));
                    return;
                }
                if (event.pointerId !== gesture.id || gesture.mode === 'vertical') return;
                if (gesture.mode === 'pending') {
                    const dx = Math.abs(event.clientX - gesture.x);
                    const dy = Math.abs(event.clientY - gesture.y);
                    if (event.pointerType !== 'mouse' && dy >= dragThreshold && dy > dx) {
                        gesture.mode = 'vertical';
                        suppressClick = true;
                        return;
                    }
                    if (dx < dragThreshold || dx < dy) return;
                    gesture.mode = gesture.selectable ? 'range' : 'crosshair';
                    if (gesture.mode === 'range') {
                        if (svg.isConnected) svg.setPointerCapture(event.pointerId);
                        svg.querySelector('line.sparkline-crosshair')?.setAttribute('visibility', 'hidden');
                    }
                }
                const pos = relPos(event);
                if (gesture.mode === 'range') {
                    const range = selection(gesture.start, pos, gesture.buckets);
                    showSelection(range.startX, range.endX);
                } else {
                    crosshair('svgvis-crosshair-move', pos);
                }
            });

            svg.addEventListener('pointerup', event => {
                if (event.pointerId !== gesture?.id) return;
                const {start, mode, buckets} = gesture;
                gesture = null;
                if (mode !== 'range') return;
                suppressClick = true;
                const pos = relPos(event);
                if (pos === start) {
                    band()?.remove();
                    return;
                }
                const range = selection(start, pos, buckets);
                showSelection(range.startX, range.endX);
                svg.dispatchEvent(new CustomEvent('svgvis-range-select', {detail: range}));
            });

            function cancelPointer(event) {
                if (event.pointerId === gesture?.id) cancelGesture();
            }
            svg.addEventListener('pointercancel', cancelPointer);
            svg.addEventListener('lostpointercapture', cancelPointer);
            svg.addEventListener('pointerleave', event => {
                if (!svg.hasPointerCapture(event.pointerId)) cancelPointer(event);
            });

            svg.addEventListener('click', event => {
                if (suppressClick) {
                    suppressClick = false;
                    return;
                }
                const rect = band();
                if (rect) {
                    rect.remove();
                    svg.dispatchEvent(new CustomEvent('svgvis-range-clear'));
                }
                crosshair('svgvis-crosshair-pick', relPos(event));
            });
            """, viewBoxWidth, fontSize, height);

        if (pointerEventsRegistered) {
            return;
        }
        pointerEventsRegistered = true;
        getElement().addEventListener("svgvis-crosshair-move", this::crosshairEvent)
                .debounce(300).addEventData("event.detail");
        getElement().addEventListener("svgvis-crosshair-pick", this::crosshairEvent)
                .addEventData("event.detail");
        getElement().addEventListener("svgvis-range-select", event -> {
            double start = event.getEventData().path("event.detail.startX").asDouble(Double.NaN);
            double end = event.getEventData().path("event.detail.endX").asDouble(Double.NaN);
            if (rangeSelectionListener != null && 0 <= start && start < end && end <= 1) {
                rangeSelectionListener.accept(new RangeSelection(start, end));
            }
        }).addEventData("event.detail.startX").addEventData("event.detail.endX");
        getElement().addEventListener("svgvis-range-clear", event -> {
            if (rangeSelectionListener != null && rangeSelectionClearListener != null) {
                rangeSelectionClearListener.run();
            }
        });
    }

    private void crosshairEvent(DomEvent event) {
        double relPos = Math.max(0, Math.min(1, event.getEventData().get("event.detail").asDouble()));
        if (crosshairListener != null) {
            crosshairListener.accept(relPos);
        }
    }

    /**
     * Draws the chart now. Rarely needed, as changes are drawn by themselves
     * before the next response; after drawing, the data is dropped to save
     * session memory.
     */
    public void draw() {
        dirty = false;
        getElement().removeAllChildren();
        getElement().removeAttribute("data-range-buckets");
        if (rangeSelectionListener != null) {
            getElement().executeJs("this._resetRangeSelection?.()");
        }

        drawnTimeAxis = null;
        boolean hasTimeRange = timeRange && fixedXMin < fixedXMax;
        if (dataPoints.isEmpty() && additionalSeries.stream()
                .noneMatch(series -> !series.data().isEmpty() && (hasTimeRange || series instanceof DataSeries))) {
            return;
        }

        TimeAxis requested = hasTimeRange ? new TimeAxis(fixedXMin, fixedXMax) : null;
        TimeAxis axis = requested == null ? null : includeEdgeBuckets(requested);
        drawnTimeAxis = axis;
        // Line input was normalised against the requested bounds when it was supplied.
        double lineLeft = axis == null ? 0 : axis.fraction(requested.start()) * viewBoxWidth;
        double lineWidth = axis == null ? viewBoxWidth : requested.span() / axis.span() * viewBoxWidth;
        DoubleUnaryOperator lineX = x -> lineLeft + x * lineWidth;

        Color axesColor = labelColor != null ? labelColor : lineColor;

        // Gaps come from the data as it is: a downsampler's points are unevenly spaced
        List<double[]> primaryGaps = showGaps ? gapsIn(dataPoints) : List.of();
        List<DataPoint> smoothedPrimary = smooth(dataPoints);
        List<Series> seriesToDraw = new ArrayList<>();
        List<List<double[]>> seriesGaps = new ArrayList<>();
        for (Series series : additionalSeries) {
            if (series instanceof DataSeries line) {
                seriesGaps.add(showGaps ? gapsIn(line.data()) : List.of());
                seriesToDraw.add(new DataSeries(smooth(line.data()), line.color(), line.ownScale(),
                        line.unit(), line.lineStyle()));
            } else {
                seriesGaps.add(List.of());
                seriesToDraw.add(series);
            }
        }

        // Compute global min/max across primary and all additional series
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (DataPoint dp : smoothedPrimary) {
            if (dp.y() < min) min = dp.y();
            if (dp.y() > max) max = dp.y();
        }
        boolean sharedBars = false;
        for (Series series : seriesToDraw) {
            if (series.ownScale()) {
                continue;
            }
            if (series instanceof BarSeries bars) {
                if (hasTimeRange && !bars.data().isEmpty()) {
                    sharedBars = true;
                    max = Math.max(max, visibleBarMax(bars, requested));
                }
                continue;
            }
            for (DataPoint dp : series.data()) {
                if (dp.y() < min) min = dp.y();
                if (dp.y() > max) max = dp.y();
            }
        }

        // Expand the y-axis scale to keep reference lines visible
        for (ReferenceLine ref : referenceLines) {
            if (ref.value() < min) min = ref.value();
            if (ref.value() > max) max = ref.value();
        }

        if (sharedBars) {
            min = 0;
            max = barScaleMax(max);
        }
        boolean hasSharedScale = min <= max;
        if (!hasSharedScale) {
            min = 0;
            max = 1;
        }

        // Add a small padding when everything coincides on a single y value
        // (e.g. perfectly flat data and a reference line at the same value),
        // avoiding a division by zero below and centering the flat line.
        if (!sharedBars && max - min < 1e-9) {
            double padding = max == 0 ? 1.0 : Math.abs(max) * 0.05;
            min -= padding;
            max += padding;
        }

        double minY = height + fontSize;
        double maxY = fontSize;

        LineElement minLine = faint(stroked(new LineElement()
                .from(0, minY)
                .to(viewBoxWidth, minY), axesColor)
                .strokeWidth(1)
                .strokeDasharray(2, 2), GRID_OPACITY, "sparkline-grid");

        LineElement maxLine = faint(stroked(new LineElement()
                .from(0, maxY)
                .to(viewBoxWidth, maxY), axesColor)
                .strokeWidth(1)
                .strokeDasharray(2, 2), GRID_OPACITY, "sparkline-grid");

        getElement().appendChild(minLine);
        getElement().appendChild(maxLine);

        if (hasTimeRange && dayGridZone != null) {
            appendDayGrid(axis, axesColor);
        }

        List<OwnScale> ownScales = new ArrayList<>();
        double[][] ownRanges = new double[seriesToDraw.size()][];
        StringJoiner selectionBuckets = new StringJoiner(",");
        // Draw bars before lines. Collect the right-hand labels in insertion order.
        for (int i = 0; i < seriesToDraw.size(); i++) {
            Series series = seriesToDraw.get(i);
            if (series.data().isEmpty() || (series instanceof BarSeries && !hasTimeRange)) {
                continue;
            }
            if (series.ownScale()) {
                double[] range = series instanceof BarSeries bars
                        ? new double[]{0, barScaleMax(visibleBarMax(bars, requested))} : range(series.data());
                ownRanges[i] = range;
                ownScales.add(new OwnScale(series, range, i + 2));
            }
            if (series instanceof BarSeries bars) {
                appendBars(bars, requested, axis, ownRanges[i] == null ? max : ownRanges[i][1], i + 2,
                        selectionBuckets);
            }
        }

        if (hasTimeRange) {
            appendVerticalMarkers(axis, axesColor);
        }
        if (selectionBuckets.length() > 0) {
            getElement().setAttribute("data-range-buckets", selectionBuckets.toString());
        }

        // Draw additional lines first so the primary line is on top.
        for (int i = 0; i < seriesToDraw.size(); i++) {
            if (seriesToDraw.get(i) instanceof DataSeries line && !line.data().isEmpty()) {
                double[] ownRange = ownRanges[i];
                appendLine(line.data(), seriesGaps.get(i), lineX, line.color(), line.lineStyle(),
                        ownRange == null ? min : ownRange[0], ownRange == null ? max : ownRange[1],
                        "sparkline-series", "sparkline-series-" + (i + 2));
            }
        }

        // Draw primary series
        appendLine(smoothedPrimary, primaryGaps, lineX, lineColor, lineStyle, min, max, "sparkline-line");

        // Draw reference lines on top of the data, with a faint default color
        for (ReferenceLine ref : referenceLines) {
            if (ref.value() < min) {
                continue;
            }
            double y = height - (ref.value() - min) / (max - min) * height + fontSize;
            LineElement refLine = stroked(new LineElement()
                    .from(0, round(y))
                    .to(viewBoxWidth, round(y)), ref.color() != null ? ref.color() : lineColor)
                    .strokeWidth(1)
                    .strokeDasharray(4, 2);
            // Only the default colour is faint; an explicit one is the caller's choice
            if (ref.color() == null) {
                faint(refLine, REFERENCE_LINE_OPACITY, null);
            }
            refLine.getClassList().add("sparkline-reference");
            getElement().appendChild(refLine);

            if (ref.label() != null) {
                // Keep the label fully opaque (only the line itself is faint)
                Color labelColor = ref.color() != null ? ref.color() : lineColor;
                TextElement refLabel = filled(new TextElement(viewBoxWidth, round(y - 2), ref.label())
                        .fontSize(fontSize)
                        .textAnchor(TextElement.TextAnchor.END), labelColor);
                refLabel.getClassList().add("sparkline-reference");
                getElement().appendChild(refLabel);
            }
        }

        // Labels
        // Locale.ROOT: the JVM's default locale is the server's, not the viewer's
        if (hasSharedScale) {
            appendScaleLabels(0, TextElement.TextAnchor.START, min, max, unit, axesColor, "sparkline-line-label");
        }
        appendOwnScaleLabels(ownScales);

        if (title != null) {
            // With a second scale at the right, the title moves to the middle
            boolean centred = !ownScales.isEmpty();
            TextElement titleLabel = filled(new TextElement(centred ? viewBoxWidth / 2.0 : viewBoxWidth, fontSize - 2.5, title)
                    .fontSize(fontSize)
                    .fontWeight(TextElement.FontWeight.BOLD)
                    .textAnchor(centred ? TextElement.TextAnchor.MIDDLE : TextElement.TextAnchor.END), axesColor);
            titleLabel.getClassList().add("sparkline-title");
            getElement().appendChild(titleLabel);
        }

        if (timeScaleStart != null) {
            TextElement startLabel = axisLabel(filled(new TextElement(lineLeft, height + 3 * fontSize, timeScaleStart)
                    .fontSize(fontSize)
                    .textAnchor(TextElement.TextAnchor.START), axesColor));
            startLabel.getClassList().add("sparkline-time-label");
            getElement().appendChild(startLabel);
        }
        if (timeScaleEnd != null) {
            TextElement endLabel = axisLabel(filled(new TextElement(lineLeft + lineWidth, height + 3 * fontSize, timeScaleEnd)
                    .fontSize(fontSize)
                    .textAnchor(TextElement.TextAnchor.END), axesColor));
            endLabel.getClassList().add("sparkline-time-label");
            getElement().appendChild(endLabel);
        }

        if (crosshairEnabled) {
            crosshairLine = faint(stroked(new LineElement()
                    .from(0, fontSize)
                    .to(0, height + fontSize), lineColor)
                    .strokeWidth(1), REFERENCE_LINE_OPACITY, "sparkline-crosshair");
            crosshairLine.setAttribute("visibility", "hidden");
            getElement().appendChild(crosshairLine);
        }

        getElement().executeJs("this._updateTextScale?.()");

        // Clear data after drawing - SVG elements are already created,
        // data is no longer needed and would only consume session memory.
        // Only clear if attached (otherwise onAttach will call draw() again).
        if (getElement().getNode().isAttached()) {
            dataPoints = new ArrayList<>();
            additionalSeries = new ArrayList<>();
            dataDropped = true;
        }
    }

    private void appendVerticalMarkers(TimeAxis axis, Color axesColor) {
        for (VerticalMarker marker : verticalMarkers) {
            if (marker.epochMillis() < axis.start() || marker.epochMillis() > axis.end()) {
                continue;
            }
            double x = axis.fraction(marker.epochMillis()) * viewBoxWidth;
            Color color = marker.color() != null ? marker.color() : axesColor;
            appendVerticalLine(x, color, "sparkline-marker");
            if (marker.label() != null) {
                boolean leftHalf = x <= viewBoxWidth / 2.0;
                TextElement label = axisLabel(filled(new TextElement(round(x), 2 * fontSize, marker.label())
                        .fontSize(fontSize)
                        .textAnchor(leftHalf ? TextElement.TextAnchor.START : TextElement.TextAnchor.END), color));
                label.getClassList().add("sparkline-marker-label");
                getElement().appendChild(label);
            }
        }
    }

    private void appendDayGrid(TimeAxis axis, Color axesColor) {
        LocalDate day = Instant.ofEpochMilli((long) Math.floor(axis.start())).atZone(dayGridZone).toLocalDate();
        long midnight = midnightMillis(day);
        while (midnight < axis.end()) {
            LocalDate nextDay = day.plusDays(1);
            long nextMidnight = midnightMillis(nextDay);
            // A zone transition can skip an entire date.
            if (nextMidnight > midnight) {
                if (midnight > axis.start()) {
                    appendVerticalLine(axis.fraction(midnight) * viewBoxWidth, axesColor, "sparkline-day");
                }
                double left = axis.fraction(Math.max(midnight, axis.start())) * viewBoxWidth;
                double right = axis.fraction(Math.min(nextMidnight, axis.end())) * viewBoxWidth;
                String weekday = day.getDayOfWeek().getDisplayName(TextStyle.SHORT, dayGridLocale);
                TextElement label = axisLabel(filled(new TextElement(round((left + right) / 2),
                        height + 3 * fontSize, weekday).fontSize(fontSize)
                        .textAnchor(TextElement.TextAnchor.MIDDLE), axesColor));
                label.getClassList().add("sparkline-day-label");
                label.setAttribute("data-day-width", String.valueOf(right - left));
                label.setAttribute("visibility", "hidden");
                getElement().appendChild(label);
            }
            day = nextDay;
            midnight = nextMidnight;
        }
    }

    private long midnightMillis(LocalDate day) {
        return day.atStartOfDay(dayGridZone).toInstant().toEpochMilli();
    }

    private void appendVerticalLine(double x, Color color, String className) {
        double roundedX = round(x);
        LineElement line = faint(stroked(new LineElement()
                .from(roundedX, fontSize)
                .to(roundedX, height + fontSize), color)
                .strokeWidth(1), GRID_OPACITY, className);
        getElement().appendChild(line);
    }

    /**
     * The min and max of a scale: the max above the top grid line, the min below
     * the bottom one, on a row of its own above the times. Both stay out of the
     * plot, where a curve at its extreme would run right through them.
     */
    private void appendScaleLabels(double x, TextElement.TextAnchor anchor, double min, double max,
                                   String unit, Color color, String className) {
        String suffix = unit != null ? unit : "";
        double[][] positions = {{height + 2 * fontSize - 1, min}, {fontSize - 3, max}};
        for (double[] position : positions) {
            // Locale.ROOT: the JVM's default locale is the server's, not the viewer's
            TextElement label = axisLabel(filled(new TextElement(x, position[0],
                    String.format(Locale.ROOT, "%.1f", position[1]) + suffix)
                    .fontSize(fontSize)
                    .fontWeight(TextElement.FontWeight.BOLD)
                    .textAnchor(anchor), color));
            label.getClassList().add(className);
            getElement().appendChild(label);
        }
    }

    /** The gaps of normalized data, as {from, to} ranges of its 0–1 x. */
    private static List<double[]> gapsIn(List<DataPoint> data) {
        double[] xs = new double[data.size()];
        for (int i = 0; i < xs.length; i++) {
            xs[i] = data.get(i).x();
        }
        return SparkLineGeometry.gaps(xs);
    }

    private record OwnScale(Series series, double[] range, int number) {
    }

    /**
     * The scales of the series with their own, at the right edge: one text per
     * row, a span per series in its colour, so the browser lays them side by
     * side however wide each number is.
     */
    private void appendOwnScaleLabels(List<OwnScale> scales) {
        if (scales.isEmpty()) {
            return;
        }
        double[] rows = {height + 2 * fontSize - 1, fontSize - 3};
        for (int row = 0; row < rows.length; row++) {
            TextElement text = axisLabel(new TextElement(viewBoxWidth, rows[row], "")
                    .fontSize(fontSize)
                    .fontWeight(TextElement.FontWeight.BOLD)
                    .textAnchor(TextElement.TextAnchor.END));
            for (int i = 0; i < scales.size(); i++) {
                OwnScale scale = scales.get(i);
                String unit = scale.series().unit() != null ? scale.series().unit() : "";
                // Locale.ROOT: the JVM's default locale is the server's, not the viewer's
                TSpanElement span = filled(new TSpanElement(
                        String.format(Locale.ROOT, "%.1f", scale.range()[row == 0 ? 0 : 1]) + unit), scale.series().color());
                if (i > 0) {
                    span.dx(fontSize);
                }
                span.getClassList().add("sparkline-series-label");
                span.getClassList().add("sparkline-series-label-" + scale.number());
                text.appendChild(span);
            }
            getElement().appendChild(text);
        }
    }

    /** Min and max of a series, padded when it is flat so that it can be scaled. */
    private static double[] range(List<DataPoint> data) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (DataPoint dp : data) {
            min = Math.min(min, dp.y());
            max = Math.max(max, dp.y());
        }
        if (data.isEmpty()) {
            return new double[]{0, 1};
        }
        if (max - min < 1e-9) {
            double padding = max == 0 ? 1.0 : Math.abs(max) * 0.05;
            min -= padding;
            max += padding;
        }
        return new double[]{min, max};
    }

    private TimeAxis includeEdgeBuckets(TimeAxis requested) {
        double start = requested.start();
        double end = requested.end();
        for (Series series : additionalSeries) {
            if (series instanceof BarSeries bars) {
                for (DataPoint point : bars.data()) {
                    if (requested.overlaps(point.x(), bars.bucketMillis())) {
                        start = Math.min(start, point.x());
                        end = Math.max(end, point.x() + bars.bucketMillis());
                    }
                }
            }
        }
        return start == requested.start() && end == requested.end() ? requested : new TimeAxis(start, end);
    }

    private double visibleBarMax(BarSeries series, TimeAxis requested) {
        double max = 0;
        for (DataPoint point : series.data()) {
            if (Double.isFinite(point.y()) && requested.overlaps(point.x(), series.bucketMillis())) {
                max = Math.max(max, point.y());
            }
        }
        return max;
    }

    private double barScaleMax(double max) {
        double upper = Math.max(minScaleMax, max);
        return upper > 0 ? upper : 1;
    }

    private void appendBars(BarSeries series, TimeAxis requested, TimeAxis axis, double max, int number,
                            StringJoiner selectionBuckets) {
        double baseline = height + fontSize;
        double bucketWidth = series.bucketMillis() / axis.span() * viewBoxWidth;
        Map<Double, StringJoiner> paths = new LinkedHashMap<>();
        for (int i = 0; i < series.data().size(); i++) {
            DataPoint point = series.data().get(i);
            if (!requested.overlaps(point.x(), series.bucketMillis())) {
                continue;
            }
            double start = axis.fraction(point.x());
            selectionBuckets.add(String.valueOf(start))
                    .add(String.valueOf(axis.fraction(point.x() + series.bucketMillis())));
            double opacity = series.opacities().isEmpty() ? 1 : series.opacities().get(i);
            if (opacity == 0 || point.y() <= 0 || !Double.isFinite(point.y())) {
                continue;
            }
            double top = baseline - point.y() / max * height;
            paths.computeIfAbsent(opacity, ignored -> new StringJoiner(","))
                    .add(String.valueOf(start * viewBoxWidth)).add(String.valueOf(top));
        }
        if (paths.isEmpty()) {
            return;
        }

        SvgGraphicsElement group = filled(new SvgGraphicsElement("g"), series.color());
        group.getClassList().add("sparkline-bars");
        group.getClassList().add("sparkline-bars-" + number);
        group.setAttribute("data-bucket-width", String.valueOf(bucketWidth));
        group.setAttribute("data-bar-baseline", String.valueOf(baseline));
        group.setAttribute("data-bar-style", series.style().name());
        if (series.style() == BarStyle.OUTLINED) {
            stroked(group, series.color()).strokeWidth(0.75);
            group.setAttribute("fill-opacity", "0.2");
        }
        for (var entry : paths.entrySet()) {
            PathElement path = new PathElement();
            path.setAttribute("data-bar-points", entry.getValue().toString());
            if (series.style() == BarStyle.OUTLINED) {
                path.setAttribute("vector-effect", "non-scaling-stroke");
            }
            if (entry.getKey() != 1) {
                path.setAttribute("opacity", String.valueOf(entry.getKey()));
            }
            group.appendChild(path);
        }
        getElement().appendChild(group);
    }

    /**
     * Draws a series as one path through its points, a monotone curve or
     * straight segments, broken where the data has a gap. Gaps are bridged with a
     * faint dashed line: the curve does not pretend to know what happened there,
     * but the eye can still follow the series.
     */
    private void appendLine(List<DataPoint> seriesData, List<double[]> gaps, DoubleUnaryOperator xPosition,
                            Color color, LineStyle lineStyle,
                            double min, double max, String... classNames) {
        List<double[]> points = new ArrayList<>(seriesData.size());
        for (DataPoint dp : seriesData) {
            double x = xPosition.applyAsDouble(dp.x());
            double y = height - (dp.y() - min) / (max - min) * height + fontSize;
            points.add(new double[]{x, y});
        }
        List<double[]> screenGaps = gaps.stream()
                .map(g -> new double[]{xPosition.applyAsDouble(g[0]), xPosition.applyAsDouble(g[1])}).toList();
        List<List<double[]>> runs = SparkLineGeometry.splitAtGaps(points, screenGaps);
        if (runs.isEmpty()) {
            return;
        }

        PathElement line = dataStroke(stroked(new PathElement().noFill(), color));
        for (List<double[]> run : runs) {
            double[] first = run.getFirst();
            line.moveTo(round(first[0]), round(first[1]));
            if (run.size() == 1) {
                // A lone reading between gaps: a dot, as a zero-length segment with round caps
                line.lineTo(round(first[0]) + 0.1, round(first[1]));
                line.setAttribute("stroke-linecap", "round");
            } else if (useBezierCurve) {
                for (double[] c : SparkLineGeometry.monotoneCurve(run)) {
                    line.cubicBezierTo(round(c[0]), round(c[1]), round(c[2]), round(c[3]), round(c[4]), round(c[5]));
                }
            } else {
                for (int i = 1; i < run.size(); i++) {
                    line.lineTo(round(run.get(i)[0]), round(run.get(i)[1]));
                }
            }
        }
        if (lineStyle == LineStyle.DASHED) {
            line.setAttribute("stroke-dasharray", "5 4");
            line.getClassList().add("sparkline-dashed");
        } else if (lineStyle == LineStyle.DOTTED) {
            line.setAttribute("stroke-dasharray", "1 4");
            line.setAttribute("stroke-linecap", "round");
            line.getClassList().add("sparkline-dotted");
        }
        for (String className : classNames) {
            line.getClassList().add(className);
        }
        getElement().appendChild(line);

        if (runs.size() > 1) {
            PathElement bridges = faint(stroked(new PathElement().noFill(), color)
                    .strokeWidth(1)
                    .strokeDasharray(3, 3), GAP_OPACITY, "sparkline-gap");
            for (int i = 1; i < runs.size(); i++) {
                double[] from = runs.get(i - 1).getLast();
                double[] to = runs.get(i).getFirst();
                bridges.moveTo(round(from[0]), round(from[1]));
                bridges.lineTo(round(to[0]), round(to[1]));
            }
            getElement().appendChild(bridges);
        }
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }

    /**
     * Strokes in the given colour, or in currentColor without one. Every stroke
     * keeps its width however the chart is stretched: the viewBox is scaled
     * without keeping its aspect ratio, which would otherwise draw steep segments
     * thicker than flat ones.
     */
    private static <T extends SvgGraphicsElement> T stroked(T element, Color color) {
        if (color != null) {
            element.stroke(color);
        } else {
            element.stroke("currentColor");
        }
        element.setAttribute("vector-effect", "non-scaling-stroke");
        return element;
    }

    private static <T extends SvgGraphicsElement> T dataStroke(T element) {
        return element.strokeWidth(DATA_STROKE_WIDTH);
    }

    private static <T extends SvgGraphicsElement> T filled(T element, Color color) {
        if (color != null) {
            element.fill(color);
        } else {
            element.fill("currentColor");
        }
        return element;
    }

    private static <T extends SvgGraphicsElement> T faint(T element, double opacity, String className) {
        element.setAttribute("stroke-opacity", String.valueOf(opacity));
        if (className != null) {
            element.getClassList().add(className);
        }
        return element;
    }

    private static TextElement axisLabel(TextElement label) {
        label.setAttribute("fill-opacity", String.valueOf(AXIS_LABEL_OPACITY));
        label.getClassList().add("sparkline-label");
        return label;
    }


    private List<DataPoint> smooth(List<DataPoint> data) {
        return switch (smoothing) {
            case MOVING_AVERAGE -> SparkLineGeometry.movingAverage(data, TARGET_POINTS);
            case RDP -> applyRdpToDataPoints(data);
            case LTTB -> SparkLineGeometry.lttb(data, LTTB_POINTS);
            case NONE -> data;
        };
    }

    /**
     * Applies RDP algorithm to reduce data points while preserving shape.
     * Works on normalized DataPoints (x in 0-1 range).
     */
    private List<DataPoint> applyRdpToDataPoints(List<DataPoint> data) {
        if (data.size() < 3) {
            return data;
        }

        // Find min/max y for normalization (to make epsilon scale-independent)
        double minY = data.stream().mapToDouble(DataPoint::y).min().orElse(0);
        double maxY = data.stream().mapToDouble(DataPoint::y).max().orElse(1);
        double rangeY = maxY - minY;
        if (rangeY < 0.001) rangeY = 1;

        // Convert to double[] with normalized y values
        List<double[]> points = new ArrayList<>(data.size());
        for (DataPoint dp : data) {
            double normalizedY = (dp.y() - minY) / rangeY;
            points.add(new double[]{dp.x(), normalizedY});
        }

        // Apply RDP with epsilon relative to normalized scale
        double normalizedEpsilon = rdpEpsilon / viewBoxWidth;
        List<double[]> reduced = ramerDouglasPeucker(points, normalizedEpsilon);

        // Convert back to DataPoints with original y values
        List<DataPoint> result = new ArrayList<>(reduced.size());
        for (double[] pt : reduced) {
            double originalY = pt[1] * rangeY + minY;
            result.add(new DataPoint(pt[0], originalY));
        }

        return result;
    }

    private List<double[]> ramerDouglasPeucker(List<double[]> points, double epsilon) {
        if (points.size() < 3) {
            return new ArrayList<>(points);
        }

        double maxDist = 0;
        int maxIndex = 0;
        double[] first = points.getFirst();
        double[] last = points.getLast();

        for (int i = 1; i < points.size() - 1; i++) {
            double dist = perpendicularDistance(points.get(i), first, last);
            if (dist > maxDist) {
                maxDist = dist;
                maxIndex = i;
            }
        }

        if (maxDist > epsilon) {
            List<double[]> left = ramerDouglasPeucker(points.subList(0, maxIndex + 1), epsilon);
            List<double[]> right = ramerDouglasPeucker(points.subList(maxIndex, points.size()), epsilon);

            List<double[]> result = new ArrayList<>(left.subList(0, left.size() - 1));
            result.addAll(right);
            return result;
        } else {
            List<double[]> result = new ArrayList<>(2);
            result.add(first);
            result.add(last);
            return result;
        }
    }

    private double perpendicularDistance(double[] point, double[] lineStart, double[] lineEnd) {
        double dx = lineEnd[0] - lineStart[0];
        double dy = lineEnd[1] - lineStart[1];

        double lineLengthSquared = dx * dx + dy * dy;
        if (lineLengthSquared == 0) {
            dx = point[0] - lineStart[0];
            dy = point[1] - lineStart[1];
            return Math.sqrt(dx * dx + dy * dy);
        }

        double area2 = Math.abs(
                (lineEnd[0] - lineStart[0]) * (lineStart[1] - point[1]) -
                (lineStart[0] - point[0]) * (lineEnd[1] - lineStart[1])
        );

        return area2 / Math.sqrt(lineLengthSquared);
    }
}
