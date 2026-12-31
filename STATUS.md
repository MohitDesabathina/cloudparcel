# Development notes

GitHub records December 30, 2026 (UTC) as the creation date of this repository. Earlier commit dates include reconstructed milestones and cannot establish the original development timeline. For example, the [version of SPEC.md recorded on 2025-02-20](https://github.com/MohitDesabathina/cloudparcel/blob/b28db16ac2b9e4eeed640c51ff9ba5a65a82bf26/SPEC.md) contains a reference to 2026-12-29.

Earlier work logs refer to “Agent 2.” The [documentation change](https://github.com/MohitDesabathina/cloudparcel/commit/2e405f92befb42e29a6daf7f703271623bd17248) preserves the original wording in its diff. That label does not identify the author of individual code changes.

OpenAI Codex assisted with documentation and CI configuration. See the [workflow](.github/workflows/ci.yml) for the checks it runs and [GitHub Actions](https://github.com/MohitDesabathina/cloudparcel/actions/workflows/ci.yml) for results by commit. The [benchmark notes](BENCHMARK.md) describe the available measurements.

## Historical log

The entries below retain the original build notes. Pending tasks, local paths and packaging results reflect those runs. Some referenced files are outside this repository. Follow the [README](README.md) for current instructions.

# IMPLEMENTING | New app. Requirements inspected. Next resolve S3Mock, ElasticMQ and CDK compatibility.
Fixed SQS builder argument. Maven test 1/1 exit 0 59.261s evidence/cloud2.log. Multipart storage and restart verified. Next transfer and CDK assertions.
Maven -o test 2/2 in 64s exit 0 including CDK App.synth. verify offline setup 979 entries exit 0. Packaged probe HTTP resume, scan, signed download 5242883 bytes verified 15.845s and 28.617s exit 0. Light/dark inspected. OSV 304 rows, four flags. Next benchmark and release.
mvnw.cmd -q -Dtest=CloudTest -Dfull=true test exit 0, 50 measured downloads. See evidence/download.csv. Next Unicode release check.

## VERIFYING | Independent review pending
pwsh -File release.ps1 exit 0. .release/20058c6 setup.bat offline 35.619s, fast 47.145s 1 integration case, full 163.821s 2 cases including CDK App.synth, launcher 52.907s all exit 0. Packaged restart and signed download verified. node ../../.tools-reverse/keyboard35.cjs exit 0 6 focus checks and clean transfer. .release/cache-negative Setup.java offline rejected absent and modified JAR with exit 1 each. Before/after manifest SHA256 1406B49753409C1770FFCF9F1BFDC292AC51CD7AAFA5F287D726E154E601C7F6. source-1.zip SHA256 BD70CA256C60C47E0FA9D4ABCDEE860AADE78862EADB46114D96D110E48B2346 identical second ZIP.
Only STATUS changed after packaging. Independent reviewer should verify hashes, repeat interrupted transfer and inspect generated template with no deployment. Java synthesis only, no CLI, Docker profile, live cloud or Mac verification. No independent verdict.
The original ZIPs and TRANSFER.sha256 predate these changes.
