# Local download verification

The [CI workflow](.github/workflows/ci.yml) measures the following operation on a shared GitHub runner.

**One verified download from S3Mock** · 50 samples from `target/download.csv`.

Open a successful [workflow run](https://github.com/MohitDesabathina/cloudparcel/actions/workflows/ci.yml) to see p50, p95 and p99 in milliseconds. The summary sorts nanoseconds and takes one-based rank `ceil(n × p / 100)`. The measurement step also prints the numeric samples in its log. Timing varies with runner load. The check validates the sample count and format, without a latency threshold.

## Historical workstation results

The original raw files are unavailable in this checkout. The figures below describe a separate run and cannot be verified from the new CI timings.

Windows 11 Intel i5-12500T, Temurin 21.0.13.1+2. One persisted clean 5,242,883-byte synthetic object. Three warmups then 50 serial downloads through Transfers.fetch, including signature validation, S3Mock GET and SHA-256. Browser transport excluded. Nearest rank p50 52.2229 ms, p95 86.0562 ms, p99 88.3842 ms. New runs write nanoseconds to `target/download.csv`. Only one warmed object. Not representative of remote storage.

The test creates the signed link before starting the timer and checks the downloaded length afterward. Multipart upload, scanning and storage restart run outside the timed section.

## Reproduce locally

After setup, run `verify.bat full` in the project root on Windows. The CSV is generated locally. The original run’s `evidence/download.csv` is absent from this checkout, so the reported figures are historical and cannot be recomputed from the repository alone. To check a new run, sort the nanoseconds, select one-based ranks `ceil(n × p / 100)` for p = 50, 95 and 99, and divide by 1,000,000 for milliseconds.
