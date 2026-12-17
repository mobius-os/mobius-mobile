# Widget runtime (copies)

`runtime.js` and `spec-v1.schema.json` are copies of `backend/app/widgets/` in the platform repo
(mobius-os/mobius). They are the home-screen widget contract: the phone runs this exact
`runtime.js` (see `QuickJsWidgetEngine`), so bindings, `each`, `grid` and limits behave as in the
chat preview and the server's test run. Never edit them here.

Update them together, with the example specs and test fixtures, by running
`scripts/update-widget-runtime.sh <path to the mobius-os/mobius checkout>`, and commit the result.
The colors, spacing and text styles in `WidgetLook.kt` and `WidgetTree.kt` mirror `PALETTE`,
`SPACING` and `TEXT` in `runtime.js`; `WidgetLookParityTest` fails when they drift.
