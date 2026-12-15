package org.vaadin.svgvis.it;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.CDPSession;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Mouse;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.BoundingBox;
import in.virit.mopo.Mopo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class SvgVisualizationsIT {

    @Value("${local.server.port}")
    private int port;

    static Playwright playwright = Playwright.create();

    private Browser browser;
    private Page page;
    private Mopo mopo;

    @BeforeEach
    public void setup() {
        browser = playwright.chromium()
                .launch(new BrowserType.LaunchOptions()
                        .setHeadless(true)
                        .setDevtools(true)
                );

        page = browser.newPage();
        page.setDefaultTimeout(5000);
        mopo = new Mopo(page);
    }

    @AfterEach
    public void closePlaywright() {
        page.close();
        browser.close();
    }

    @Test
    public void smokeTestAllTestUIs() {
        String rootUrl = "http://localhost:" + port + "/";
        mopo.getViewsReportedByDevMode(browser, rootUrl).forEach(viewName -> {
            String url = rootUrl + viewName;
            page.navigate(url);
            mopo.assertNoJsErrors();
            System.out.println("Checked %s and it contained no JS errors.".formatted(viewName));
        });
    }

    @Test
    public void testWindRoseRendering() {
        String url = "http://localhost:" + port + "/windrosetestui";
        page.navigate(url);
        mopo.assertNoJsErrors();

        // Check that all WindRose components are rendered
        Locator basicWindRose = page.locator("#basic-windrose");
        basicWindRose.waitFor();
        assertThat(basicWindRose).isVisible();

        Locator multiSeriesWindRose = page.locator("#multi-series-windrose");
        assertThat(multiSeriesWindRose).isVisible();

        Locator interactiveWindRose = page.locator("#interactive-windrose");
        assertThat(interactiveWindRose).isVisible();

        Locator customSectorsWindRose = page.locator("#custom-sectors-windrose");
        assertThat(customSectorsWindRose).isVisible();

        // Verify SVG content is present
        Locator svgElements = basicWindRose.locator("circle, path, text");
        assertThat(svgElements.first()).isVisible();
    }

    @Test
    public void testWindRoseSectorClick() {
        String url = "http://localhost:" + port + "/windrosetestui";
        page.navigate(url);
        mopo.assertNoJsErrors();

        Locator interactiveWindRose = page.locator("#interactive-windrose");
        interactiveWindRose.waitFor();

        // Click on the WindRose (a sector)
        interactiveWindRose.click();

        // Check that click info is updated
        Locator clickInfo = page.locator("#click-info");
        // After click, the text should contain sector information
        page.waitForCondition(() -> !clickInfo.textContent().contains("Click a sector"));
        assertThat(clickInfo).containsText("Sector");
    }

    @Test
    public void forecastLinesMeetAndDayLabelsFitTheChart() {
        page.navigate("http://localhost:" + port + "/svgsparklinetestui");
        Locator chart = page.locator("#forecast-sparkline");
        assertThat(chart.locator(".sparkline-day")).hasCount(6);
        assertThat(chart.locator(".sparkline-day-label:visible")).hasCount(7);
        assertThat(chart.locator(".sparkline-marker-label")).hasText("now");
        assertTrue((Boolean) chart.evaluate("""
            svg => {
                const readings = svg.querySelector('.sparkline-line');
                const forecast = svg.querySelector('.sparkline-dashed');
                const end = readings.getPointAtLength(readings.getTotalLength());
                const start = forecast.getPointAtLength(0);
                return Math.hypot(end.x - start.x, end.y - start.y) < 0.1;
            }
            """));

        chart.evaluate("svg => { svg.style.width = '90px'; }");
        assertThat(chart.locator(".sparkline-day-label:visible")).hasCount(0);
        assertThat(chart.locator(".sparkline-day")).hasCount(6);
        mopo.assertNoJsErrors();
    }

    @Test
    public void turkuForecastShowsHourlyAndDailyRainTotals() {
        page.navigate("http://localhost:" + port + "/precipitation");
        Locator hourly = page.locator("#turku-hourly-rain");
        Locator daily = page.locator("#turku-daily-rain");
        assertThat(hourly.locator(".sparkline-marker")).hasCount(3);
        assertThat(hourly.locator(".sparkline-line-label").last()).hasText("1.5 mm");
        assertThat(daily.locator(".sparkline-day")).hasCount(9);
        assertThat(daily.locator(".sparkline-line-label").last()).hasText("4.6 mm");
        Locator hourlyBars = hourly.locator(".sparkline-bars path[data-bar-points][d]");
        Locator dailyBars = daily.locator(".sparkline-bars path[data-bar-points][d]");
        assertThat(hourlyBars).hasCount(1);
        assertThat(dailyBars).hasCount(1);
        assertEquals(9, hourlyBars.getAttribute("d").chars().filter(c -> c == 'M').count());
        assertEquals(7, dailyBars.getAttribute("d").chars().filter(c -> c == 'M').count());
        mopo.assertNoJsErrors();
    }

    @Test
    public void hourlyRainBarsFitTheirBucketsAndKeepTheScaleFloor() {
        page.navigate("http://localhost:" + port + "/svgsparklinetestui");
        Locator chart = page.locator("#rain-sparkline");
        Locator readings = chart.locator(".sparkline-bars-2 path[data-bar-points][d]");
        Locator forecast = chart.locator(".sparkline-bars-3 path[data-bar-points][d]");
        assertThat(readings).hasCount(1);
        assertThat(forecast).hasCount(2);
        assertThat(forecast.first()).hasAttribute("opacity", "0.2");
        assertThat(chart.locator(".sparkline-line-label").first()).hasText("0.0 mm");
        assertThat(chart.locator(".sparkline-line-label").last()).hasText("1.0 mm");
        assertThat(chart.locator(".sparkline-day")).hasCount(6);
        assertThat(chart.locator(".sparkline-marker-label")).hasText("now");

        assertTrue((Boolean) readings.evaluate("""
            path => {
                const bounds = path.getBBox();
                const svg = path.ownerSVGElement;
                const viewWidth = svg.viewBox.baseVal.width;
                const pixelsPerUnit = svg.getBoundingClientRect().width / viewWidth;
                const hourCount = path.getAttribute('d').split('Z').length - 1;
                return hourCount === 24
                    && Math.abs(bounds.x * pixelsPerUnit) < 0.01
                    && Math.abs((viewWidth / 7 - bounds.x - bounds.width) * pixelsPerUnit) < 0.01
                    && Math.abs(bounds.height - 0.18 * 110) < 0.01;
            }
            """), "24 compact hourly bars occupy 18% of the plot height and span the full day");
        mopo.assertNoJsErrors();
    }

    @Test
    public void compactBarsShareOneDividerAndOpenGapsWhenResized() {
        page.navigate("http://localhost:" + port + "/compact-bars");
        Locator filled = page.locator("#compact-filled");
        Locator divider = filled.locator(".sparkline-bar-separators");
        assertThat(divider).hasCount(1);
        assertEquals(23, divider.getAttribute("d").chars().filter(c -> c == 'M').count());
        assertTrue((Boolean) divider.evaluate("""
            path => getComputedStyle(path).stroke !== 'none'
                && getComputedStyle(path).strokeWidth === '1px'
                && path.getAttribute('vector-effect') === 'non-scaling-stroke'
            """));
        Locator filledBars = filled.locator("path[data-bar-points][d]");
        assertTrue((Boolean) filledBars.evaluate("path => path.getBBox().x === 0 && path.getBBox().width === 1000"));

        Locator outlined = page.locator("#compact-outlined");
        Locator outlinedBars = outlined.locator("path[data-bar-points][d]");
        assertThat(outlinedBars).hasCount(1);
        assertThat(outlinedBars).hasAttribute("stroke-width", "1");
        assertEquals(1, outlinedBars.getAttribute("d").chars().filter(c -> c == 'Z').count(),
                "only the first outline needs a closed left edge");
        assertThat(outlined.locator(".sparkline-bar-separators")).hasCount(0);

        filled.evaluate("svg => { svg.style.width = '320px'; }");
        assertThat(divider).hasCount(0);
        assertTrue((Boolean) filledBars.evaluate("path => path.getBBox().x > 0"));
        filled.evaluate("svg => { svg.style.width = '36px'; }");
        page.waitForCondition(() -> (Boolean) filledBars.evaluate("path => path.getBBox().x === 0"));
        assertThat(divider).hasCount(0);
        mopo.assertNoJsErrors();
    }

    @Test
    public void outlinedBarsUseSharedEdgesAfterAnAncestorScaleTransform() {
        page.navigate("http://localhost:" + port + "/compact-bars");
        Locator chart = page.locator("#compact-outlined");
        Locator bars = chart.locator("path[data-bar-points][d]");
        chart.evaluate("svg => { svg.style.maxWidth = 'none'; svg.style.width = '528px'; }");
        assertThat(bars).not().hasAttribute("stroke-width", "1");
        assertEquals(24, bars.getAttribute("d").chars().filter(c -> c == 'Z').count());

        chart.evaluate("""
            svg => {
                svg.parentElement.style.transformOrigin = 'left top';
                svg.parentElement.style.transform = 'scaleX(0.5)';
            }
            """);
        assertThat(bars).hasAttribute("stroke-width", "1");
        assertEquals(1, bars.getAttribute("d").chars().filter(c -> c == 'Z').count());
        assertTrue((Boolean) chart.evaluate("""
            svg => getComputedStyle(svg).width === '528px'
                && Math.abs(svg.getBoundingClientRect().width - 264) < 0.1
            """), "the visual width changed without changing the layout width");

        chart.evaluate("svg => { svg.parentElement.style.transform = ''; }");
        assertThat(bars).not().hasAttribute("stroke-width", "1");
        assertEquals(24, bars.getAttribute("d").chars().filter(c -> c == 'Z').count());
        mopo.assertNoJsErrors();
    }

    @Test
    public void barsKeepFullEdgeBucketsOnTheSameAxisAsLinesAndMarkers() {
        page.navigate("http://localhost:" + port + "/compact-bars");
        Locator chart = page.locator("#edge-buckets");
        Locator bars = chart.locator("path[data-bar-points][d]");
        assertThat(bars).hasCount(1);
        assertTrue((Boolean) chart.evaluate("""
            svg => {
                const width = svg.viewBox.baseVal.width;
                const d = svg.querySelector('path[data-bar-points]').getAttribute('d');
                const boxes = Array.from(d.matchAll(/M([0-9.]+) [0-9.]+H([0-9.]+)/g),
                    ([, left, right]) => Number(right) - Number(left));
                const marker = Number(svg.querySelector('.sparkline-marker').getAttribute('x1'));
                const label = Number(svg.querySelector('.sparkline-time-label:last-of-type').getAttribute('x'));
                const line = svg.querySelector('.sparkline-line');
                const start = line.getPointAtLength(0);
                const end = line.getPointAtLength(line.getTotalLength());
                return boxes.length === 24
                    && Math.abs(boxes[0] - boxes[1]) <= 0.51
                    && Math.abs(boxes[23] - boxes[22]) <= 0.51
                    && Math.abs(marker - width / 2) < 0.1
                    && Math.abs(start.x - marker) < 0.1
                    && Math.abs(end.x - label) < 0.1
                    && Math.abs(label - width * 23.5 / 24) < 0.1;
            }
            """));
        mopo.assertNoJsErrors();
    }

    @Test
    public void rangeSelectionPreviewsOnDragAndCommitsOnRelease() {
        page.navigate("http://localhost:" + port + "/range-selection");
        Locator chart = page.locator("#temperature-range");
        assertThat(chart.locator(".sparkline-line")).hasCount(1);
        chart.evaluate("""
            svg => {
                svg.picks = 0;
                svg.addEventListener('svgvis-crosshair-pick', () => svg.picks++);
            }
            """);
        BoundingBox box = chart.boundingBox();
        page.mouse().move(box.x + box.width * 0.2, box.y + 75);
        page.mouse().down();
        page.mouse().move(box.x + box.width * 0.7, box.y + 75, new Mouse.MoveOptions().setSteps(5));
        assertThat(chart.locator(".sparkline-range-selection")).isVisible();
        assertThat(page.locator("#temperature-selection")).hasText("Valitse aikaväli.");
        page.mouse().up();
        assertThat(page.locator("#temperature-selection")).containsText("Keskiarvo");
        assertEquals(0, chart.evaluate("svg => svg.picks"));
        page.mouse().click(box.x + box.width / 2, box.y + 75);
        assertEquals(1, chart.evaluate("svg => svg.picks"));
        assertThat(chart.locator(".sparkline-range-selection")).hasCount(0);
        assertThat(page.locator("#temperature-selection")).hasText("Valitse aikaväli.");

        Locator rain = page.locator("#rain-range");
        rain.scrollIntoViewIfNeeded();
        assertThat(rain.locator("path[data-bar-points][d]")).hasCount(1);
        box = rain.boundingBox();
        page.mouse().move(box.x + box.width * 0.9, box.y + 75);
        page.mouse().down();
        page.mouse().move(box.x + box.width * 0.48, box.y + 75, new Mouse.MoveOptions().setSteps(5));
        Locator band = rain.locator(".sparkline-range-selection");
        assertThat(band).isVisible();
        assertTrue((Boolean) band.evaluate("""
            band => {
                const box = band.getBBox();
                const width = band.ownerSVGElement.viewBox.baseVal.width;
                return Math.abs(box.x / width - 11 / 24) < 0.0001
                    && Math.abs((box.x + box.width) / width - 22 / 24) < 0.0001;
            }
            """));
        page.mouse().up();
        Locator rainResult = page.locator("#rain-selection");
        assertThat(rainResult).hasText("11.00–22.00 · Sademäärä 4,6 mm");
        page.mouse().move(box.x + box.width * 2.2 / 24, box.y + 75);
        page.mouse().down();
        page.mouse().move(box.x + box.width * 2.8 / 24, box.y + 75, new Mouse.MoveOptions().setSteps(5));
        page.mouse().up();
        assertThat(rainResult).hasText("02.00–03.00 · Sademäärä 0,0 mm");
        page.mouse().click(box.x + box.width / 2, box.y + 75);
        assertThat(band).hasCount(0);
        assertThat(rainResult).hasText("Valitse aikaväli.");
        assertTrue((Boolean) page.evaluate("window.getSelection().isCollapsed"));
        mopo.assertNoJsErrors();
    }

    @Test
    public void aVerticalTouchSwipeScrollsWhileAHorizontalSwipeSelects() {
        try (BrowserContext mobile = browser.newContext(new Browser.NewContextOptions()
                .setViewportSize(390, 600).setHasTouch(true).setIsMobile(true))) {
            Page phone = mobile.newPage();
            phone.setDefaultTimeout(5000);
            phone.navigate("http://localhost:" + port + "/range-selection");
            Locator chart = phone.locator("#temperature-range");
            assertThat(chart.locator(".sparkline-line")).hasCount(1);
            CDPSession touch = mobile.newCDPSession(phone);
            BoundingBox box = chart.boundingBox();
            Locator result = phone.locator("#temperature-selection");
            Locator band = chart.locator(".sparkline-range-selection");

            swipe(touch, (int) (box.x + 45), (int) (box.y + 80), 150, 0);
            assertThat(result).containsText("Keskiarvo");
            assertThat(band).isVisible();
            assertEquals(0, ((Number) phone.evaluate("window.scrollY")).intValue());
            String selected = result.innerText();
            String bandWidth = band.getAttribute("width");

            int x = (int) (box.x + box.width / 2);
            int y = (int) (box.y + box.height * 0.8);
            swipe(touch, x, y, 0, -135);
            phone.waitForFunction("() => window.scrollY > 40");
            assertThat(band).hasAttribute("width", bandWidth);
            assertThat(result).hasText(selected);
            chart.tap();
            assertThat(band).hasCount(0);
            assertThat(result).hasText("Valitse aikaväli.");
        }
    }

    private static void swipe(CDPSession session, int x, int y, int dx, int dy) {
        touch(session, "touchStart", x, y);
        for (int step = 1; step <= 10; step++) {
            touch(session, "touchMove", x + dx * step / 10, y + dy * step / 10);
        }
        touch(session, "touchEnd", x + dx, y + dy);
    }

    private static void touch(CDPSession session, String type, int x, int y) {
        JsonArray points = new JsonArray();
        if (!type.equals("touchEnd")) {
            JsonObject point = new JsonObject();
            point.addProperty("x", x);
            point.addProperty("y", y);
            points.add(point);
        }
        JsonObject event = new JsonObject();
        event.addProperty("type", type);
        event.add("touchPoints", points);
        session.send("Input.dispatchTouchEvent", event);
    }

    @Test
    public void testSvgSparkLineRendering() {
        String url = "http://localhost:" + port + "/svgsparklinetestui";
        page.navigate(url);
        mopo.assertNoJsErrors();

        // Check that all SparkLine components are rendered
        Locator basicSparkLine = page.locator("#basic-sparkline");
        basicSparkLine.waitFor();
        assertThat(basicSparkLine).isVisible();

        Locator coloredSparkLine = page.locator("#colored-sparkline");
        assertThat(coloredSparkLine).isVisible();

        Locator multiSeriesSparkLine = page.locator("#multi-series-sparkline");
        assertThat(multiSeriesSparkLine).isVisible();

        Locator interactiveSparkLine = page.locator("#interactive-sparkline");
        assertThat(interactiveSparkLine).isVisible();

        Locator noSmoothingSparkLine = page.locator("#no-smoothing-sparkline");
        assertThat(noSmoothingSparkLine).isVisible();

        Locator fluidSparkLine = page.locator("#fluid-sparkline");
        assertThat(fluidSparkLine).isVisible();

        // Verify SVG path content is present
        Locator svgPaths = basicSparkLine.locator("path, polyline, line");
        assertThat(svgPaths.first()).isVisible();
    }

    @Test
    public void testSvgSparkLineCrosshair() {
        String url = "http://localhost:" + port + "/svgsparklinetestui";
        page.navigate(url);
        mopo.assertNoJsErrors();

        Locator interactiveSparkLine = page.locator("#interactive-sparkline");
        interactiveSparkLine.waitFor();

        // Hover over the sparkline to trigger crosshair
        interactiveSparkLine.hover();

        // Check that crosshair info is updated
        Locator crosshairInfo = page.locator("#crosshair-info");
        page.waitForCondition(() -> !crosshairInfo.textContent().contains("Move mouse over"));
        assertThat(crosshairInfo).containsText("Position:");
    }

    @Test
    public void testWindRoseSvgStructure() {
        String url = "http://localhost:" + port + "/windrosetestui";
        page.navigate(url);
        mopo.assertNoJsErrors();

        Locator basicWindRose = page.locator("#basic-windrose");
        basicWindRose.waitFor();

        // Check for reference circles (4 grid circles)
        Locator circles = basicWindRose.locator("circle");
        assertThat(circles.first()).isVisible();

        // Check for cardinal direction labels
        Locator textElements = basicWindRose.locator("text");
        assertThat(textElements).not().hasCount(0);

        // Check for sector wedges (paths)
        Locator paths = basicWindRose.locator("path");
        assertThat(paths).not().hasCount(0);
    }

    @Test
    public void testSvgSparkLineSvgStructure() {
        String url = "http://localhost:" + port + "/svgsparklinetestui";
        page.navigate(url);
        mopo.assertNoJsErrors();

        Locator noSmoothingSparkLine = page.locator("#no-smoothing-sparkline");
        noSmoothingSparkLine.waitFor();

        // Check for polyline (no smoothing mode uses polyline)
        Locator polylines = noSmoothingSparkLine.locator("polyline");
        assertThat(polylines.first()).isVisible();

        // Check for dashed reference lines
        Locator lines = noSmoothingSparkLine.locator("line");
        assertThat(lines).not().hasCount(0);

        // Check for text labels (min/max values, title)
        Locator textElements = noSmoothingSparkLine.locator("text");
        assertThat(textElements).not().hasCount(0);
    }

    @Test
    public void testRealWeatherData() {
        String url = "http://localhost:" + port + "/realweatherdatatestui";
        page.navigate(url);

        // Wait for data to load (may take a few seconds for 950k records)
        page.setDefaultTimeout(30000);

        // Click Load Data button
        Locator loadButton = page.locator("text=Load Data");
        loadButton.click();

        // Wait for visualization buttons to appear
        Locator tempButton = page.locator("vaadin-button:has-text('Temperature')");
        tempButton.waitFor();

        // Click Temperature button and verify sparkline renders
        tempButton.click();
        Locator tempSparkline = page.locator("#temp-sparkline");
        tempSparkline.waitFor();
        assertThat(tempSparkline).isVisible();

        // Verify the button shows timing info after click
        page.waitForCondition(() -> tempButton.textContent().contains("ms"));
        assertThat(tempButton).containsText("server:");

        // Click Wind Rose button
        Locator windRoseButton = page.locator("vaadin-button:has-text('Wind Rose')");
        windRoseButton.click();
        Locator windRose = page.locator("#wind-rose");
        windRose.waitFor();
        assertThat(windRose).isVisible();

        // Click Pressure button
        Locator pressureButton = page.locator("vaadin-button:has-text('Pressure')");
        pressureButton.click();
        Locator pressureSparkline = page.locator("#pressure-sparkline");
        pressureSparkline.waitFor();
        assertThat(pressureSparkline).isVisible();

        // Click Solar Radiation button
        Locator solarButton = page.locator("vaadin-button:has-text('Solar')");
        solarButton.click();
        Locator solarSparkline = page.locator("#solar-sparkline");
        solarSparkline.waitFor();
        assertThat(solarSparkline).isVisible();

        mopo.assertNoJsErrors();
    }
}
