# Trade page on mobile

Web: `/terminal`. The Android app shows the same page under Trade (`/terminal?view=command&app=1`).

- Account summary and agent cards are responsive grids; position cards collapse on screens up to 760px.
- The Trade page has no HTML tables; positions, orders, history and logs are cards.
- Charts: tap or drag sideways to read a value. Vertical swipes scroll the page. Pinch zoom works on candle charts.
- Alerts: header button on the web; top bar button in the Android app. Escape closes the web panel.

Tests: `worker/trade-mobile.test.ts`.
