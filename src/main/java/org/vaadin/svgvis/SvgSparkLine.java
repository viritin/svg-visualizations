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

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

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
 * {@code sparkline-series-label-2}, ...), so page CSS can colour each.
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
    private ZoneId dayGridZone;
    private Locale dayGridLocale;
    private final List<VerticalMarker> verticalMarkers = new ArrayList<>();
    /** Null draws in currentColor, i.e. whatever colour the page gives the text around it. */
    private Color lineColor;
    private Color labelColor;
    private LineStyle lineStyle = LineStyle.SOLID;
    private List<DataSeries> additionalSeries = new ArrayList<>();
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

    /** Represents an additional data series. */
    public record DataSeries(List<DataPoint> data, Color color, boolean ownScale, String unit,
                             LineStyle lineStyle) implements java.io.Serializable {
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
    private boolean crosshairEventsRegistered;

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
        additionalSeries.add(new DataSeries(normalizeDataPoints(data), color, ownScale, unit, lineStyle));
        if (!data.isEmpty()) {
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
     * only inside a range set with {@link #setXRange(Instant, Instant)}.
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
     * Sets a fixed x-axis range using timestamps. Call this before supplying data
     * to align all series on the same time axis.
     * @param start start time (left edge of graph)
     * @param end end time (right edge of graph)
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
        changed();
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
        if (crosshairEnabled) {
            setupCrosshairEvents();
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

            new ResizeObserver(updateTextScale).observe(svg);
            svg._updateTextScale = updateTextScale;
            requestAnimationFrame(updateTextScale);
            """.formatted(viewBoxWidth, height + 3 * fontSize));
    }

    /**
     * Wires the crosshair to the pointer, the same way for a mouse, a pen and a
     * finger.
     *
     * <p>The page has to stay scrollable through the chart: on a phone a chart is
     * often most of the screen, and a finger that lands on it to scroll the page
     * must scroll the page. So the chart claims only horizontal movement
     * ({@code touch-action: pan-y}) and nothing calls {@code preventDefault}. A
     * vertical swipe is the browser's — it scrolls and cancels the pointer — and a
     * horizontal drag, a tap, a click and a hover are the crosshair's.
     *
     * <p>The browser reports the position in two events. A tap or a click is a
     * choice and goes to the server at once. Movement — a hover, a drag along the
     * curve — is debounced, and from a finger it is only reported once it is
     * clearly sideways: the first pixels of what becomes a scroll would otherwise
     * show a reading the user never asked for.
     *
     * <p>Set up once per element: the client side checks a flag, and the server
     * side listeners are registered the first time only, so a chart that is
     * detached and attached again does not report everything twice.
     */
    private void setupCrosshairEvents() {
        getElement().getStyle().set("touch-action", "pan-y");
        getElement().executeJs("""
            const svg = this;
            if (svg.__svgvisCrosshair) return;
            svg.__svgvisCrosshair = true;
            const viewBoxWidth = $0;
            const SIDEWAYS = 10;
            let touch = null;

            function relPos(event) {
                const rect = svg.getBoundingClientRect();
                return Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
            }
            function show(pos) {
                const line = svg.querySelector('line.sparkline-crosshair');
                if (!line) return;
                const x = pos * viewBoxWidth;
                line.setAttribute('x1', x);
                line.setAttribute('x2', x);
                line.setAttribute('visibility', 'visible');
            }
            function report(name, pos) {
                svg.dispatchEvent(new CustomEvent(name, {detail: pos}));
            }

            svg.addEventListener('pointerdown', event => {
                if (event.pointerType !== 'mouse') {
                    touch = {x: event.clientX, y: event.clientY, sideways: false};
                }
            });
            svg.addEventListener('pointermove', event => {
                if (event.pointerType !== 'mouse') {
                    if (!touch) return;
                    if (!touch.sideways) {
                        const dx = Math.abs(event.clientX - touch.x);
                        const dy = Math.abs(event.clientY - touch.y);
                        if (dx < SIDEWAYS || dx < dy) return;
                        touch.sideways = true;
                    }
                }
                const pos = relPos(event);
                show(pos);
                report('svgvis-crosshair-move', pos);
            });
            const lift = () => { touch = null; };
            svg.addEventListener('pointerup', lift);
            svg.addEventListener('pointercancel', lift);
            svg.addEventListener('click', event => {
                const pos = relPos(event);
                show(pos);
                report('svgvis-crosshair-pick', pos);
            });
            """, viewBoxWidth);

        if (crosshairEventsRegistered) {
            return;
        }
        crosshairEventsRegistered = true;
        getElement().addEventListener("svgvis-crosshair-move", this::crosshairEvent)
                .debounce(300).addEventData("event.detail");
        getElement().addEventListener("svgvis-crosshair-pick", this::crosshairEvent)
                .addEventData("event.detail");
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

        if (dataPoints.isEmpty() && additionalSeries.stream().allMatch(series -> series.data().isEmpty())) {
            return;
        }

        Color axesColor = labelColor != null ? labelColor : lineColor;

        // Gaps come from the data as it is: a downsampler's points are unevenly spaced
        List<double[]> primaryGaps = showGaps ? gapsIn(dataPoints) : List.of();
        List<List<double[]>> seriesGaps = new ArrayList<>();
        for (DataSeries series : additionalSeries) {
            seriesGaps.add(showGaps ? gapsIn(series.data()) : List.of());
        }

        List<DataPoint> smoothedPrimary = smooth(dataPoints);
        List<DataSeries> smoothedSeries = new ArrayList<>();
        for (DataSeries series : additionalSeries) {
            smoothedSeries.add(new DataSeries(smooth(series.data()), series.color(), series.ownScale(),
                    series.unit(), series.lineStyle()));
        }

        // Compute global min/max across primary and all additional series
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (DataPoint dp : smoothedPrimary) {
            if (dp.y() < min) min = dp.y();
            if (dp.y() > max) max = dp.y();
        }
        for (DataSeries series : smoothedSeries) {
            if (series.ownScale()) {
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

        boolean hasSharedScale = min <= max;
        if (!hasSharedScale) {
            min = 0;
            max = 1;
        }

        // Add a small padding when everything coincides on a single y value
        // (e.g. perfectly flat data and a reference line at the same value),
        // avoiding a division by zero below and centering the flat line.
        if (max - min < 1e-9) {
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

        if (timeRange && fixedXMin < fixedXMax) {
            if (dayGridZone != null) {
                appendDayGrid(axesColor);
            }
            appendVerticalMarkers(axesColor);
        }

        // Draw additional series first (so primary is on top)
        final double finalMin = min;
        final double finalMax = max;
        List<OwnScale> ownScales = new ArrayList<>();
        for (int i = 0; i < smoothedSeries.size(); i++) {
            DataSeries series = smoothedSeries.get(i);
            if (series.data().isEmpty()) {
                continue;
            }
            // Numbered from 2, the primary series being the first, for page CSS to tell them apart
            String numbered = "sparkline-series-" + (i + 2);
            if (series.ownScale()) {
                double[] range = range(series.data());
                appendLine(series.data(), seriesGaps.get(i), series.color(), series.lineStyle(), range[0], range[1],
                        "sparkline-series", numbered);
                ownScales.add(new OwnScale(series, range, i + 2));
            } else {
                appendLine(series.data(), seriesGaps.get(i), series.color(), series.lineStyle(), finalMin, finalMax,
                        "sparkline-series", numbered);
            }
        }

        // Draw primary series
        appendLine(smoothedPrimary, primaryGaps, lineColor, lineStyle, min, max, "sparkline-line");

        // Draw reference lines on top of the data, with a faint default color
        for (ReferenceLine ref : referenceLines) {
            double y = height - (ref.value() - finalMin) / (finalMax - finalMin) * height + fontSize;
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
            TextElement startLabel = axisLabel(filled(new TextElement(0, height + 3 * fontSize, timeScaleStart)
                    .fontSize(fontSize)
                    .textAnchor(TextElement.TextAnchor.START), axesColor));
            startLabel.getClassList().add("sparkline-time-label");
            getElement().appendChild(startLabel);
        }
        if (timeScaleEnd != null) {
            TextElement endLabel = axisLabel(filled(new TextElement(viewBoxWidth, height + 3 * fontSize, timeScaleEnd)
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

        getElement().executeJs("if(this._updateTextScale) requestAnimationFrame(this._updateTextScale)");

        // Clear data after drawing - SVG elements are already created,
        // data is no longer needed and would only consume session memory.
        // Only clear if attached (otherwise onAttach will call draw() again).
        if (getElement().getNode().isAttached()) {
            dataPoints = new ArrayList<>();
            additionalSeries = new ArrayList<>();
            dataDropped = true;
        }
    }

    private void appendVerticalMarkers(Color axesColor) {
        for (VerticalMarker marker : verticalMarkers) {
            if (marker.epochMillis() < fixedXMin || marker.epochMillis() > fixedXMax) {
                continue;
            }
            double x = timeX(marker.epochMillis());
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

    private void appendDayGrid(Color axesColor) {
        LocalDate day = Instant.ofEpochMilli(fixedXMin.longValue()).atZone(dayGridZone).toLocalDate();
        long midnight = midnightMillis(day);
        while (midnight < fixedXMax) {
            LocalDate nextDay = day.plusDays(1);
            long nextMidnight = midnightMillis(nextDay);
            // A zone transition can skip an entire date.
            if (nextMidnight > midnight) {
                if (midnight > fixedXMin) {
                    appendVerticalLine(timeX(midnight), axesColor, "sparkline-day");
                }
                double left = timeX(Math.max(midnight, fixedXMin));
                double right = timeX(Math.min(nextMidnight, fixedXMax));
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

    private double timeX(double epochMillis) {
        return (epochMillis - fixedXMin) / (fixedXMax - fixedXMin) * viewBoxWidth;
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
        double[][] positions = {{height + 2 * fontSize - 2, min}, {fontSize - 2, max}};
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

    private record OwnScale(DataSeries series, double[] range, int number) {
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
        double[] rows = {height + 2 * fontSize - 2, fontSize - 2};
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

    /**
     * Draws a series as one path through its points, a monotone curve or
     * straight segments, broken where the data has a gap. Gaps are bridged with a
     * faint dashed line: the curve does not pretend to know what happened there,
     * but the eye can still follow the series.
     */
    private void appendLine(List<DataPoint> seriesData, List<double[]> gaps, Color color, LineStyle lineStyle,
                            double min, double max, String... classNames) {
        List<double[]> points = new ArrayList<>(seriesData.size());
        for (DataPoint dp : seriesData) {
            double x = dp.x() * viewBoxWidth;
            double y = height - (dp.y() - min) / (max - min) * height + fontSize;
            points.add(new double[]{x, y});
        }
        List<double[]> screenGaps = gaps.stream()
                .map(g -> new double[]{g[0] * viewBoxWidth, g[1] * viewBoxWidth}).toList();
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
