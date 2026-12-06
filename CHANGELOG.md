# Changelog

## 0.1.0 (2026-12-06)

Initial release. All parameter types register both in Pipeline `parameters {}` and in the
job-config UI (*Add Parameter*), and behave like native parameters downstream (`params.NAME`
and the environment variable of the same name).

### Added

- **`smartBoolean`** — a checkbox that shows or hides other parameters (of any type, native
  included) on the Build With Parameters page. Hidden parameters are not submitted and are
  exempt from client-side validation; unknown names in `controls` are reported at config time.
- **`smartCheckbox`** — multi-select checkboxes. The submitted value is the selection joined
  with a configurable delimiter in selection order; `minSelected` client-side validation;
  config-time validation of delimiter conflicts, duplicate options and unknown defaults.
- **`smartSelect`** — a filterable single/multi dropdown whose options come from an option
  source evaluated when the build page renders:
  - `shellSource(command: …)` — one option per output line of a command run on the controller,
    with timeout, TTL cache and output-size limit;
  - `httpSource(url: …)` — GET request parsed as `jsonArray`, a simplified `jsonPath` or `textLines`,
    with Basic / Bearer authentication taken from the Jenkins credential store.
  A failing source renders an inline error with a **Retry** button instead of breaking the
  page; the parameter cannot be submitted in that state.
- **Modern Build With Parameters page** — card-style layout injected as progressive
  enhancement (no core template overridden). Kill switch:
  `-Dio.github.xvvx.smartbuildparameter.modernBuildPage=false`.
- **Modern build-history Parameters page** — true/false badges and per-selection chips plus the
  raw joined string; the remote API keeps the conventional `name`/`value` shape.
- English and Simplified Chinese UI texts (config forms, inline help, build page, history page).

### Security

- Shell sources (`shellSource`) run on the controller as the Jenkins process user; HTTP sources
(`httpSource`) are requested from the controller (SSRF surface) — both are configurable by
Job/Configure holders only.
- Secrets never leave the credential store and never appear in pages, logs or error messages.
- Option values and source errors are HTML-escaped on every page.
- The option-reload (Retry) endpoint requires Item/Build permission.
