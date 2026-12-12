# AI tools disclosure

OpenAI Codex assisted with reviewing and modifying this existing invoice-processing application, preparing synthetic invoice-layout tests, running the test/build commands, and updating project documentation.

Gemini is an optional runtime extraction service configured by the application owner through `GEMINI_API_KEY`. No live Gemini model was used to generate or validate the results in `VERIFICATION_LOG.md`. Gemini-unavailable behavior was tested against a local HTTP endpoint that deliberately returned 503; all fallback values came from PDFBox text extracted from test PDFs generated within the test run.

No API key, council invoice content, or user data is included in this disclosure. The tests used temporary synthetic PDFs and temporary database storage.
