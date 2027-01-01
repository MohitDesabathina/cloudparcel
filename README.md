# CloudParcel

CloudParcel stages synthetic files in 5 MiB parts, verifies their contents and processes them through local S3 and SQS emulators. A damaged part can be repaired without discarding the rest of the upload.

### What if an upload receipt is lost?

Run `mvn -Dtest=MultipartRetryTest test` with JDK 21 and Maven. The [integration test](src/test/java/parcel/MultipartRetryTest.java) drops the first successful part response after the SDK sends it to S3Mock. It checks that the client aborts the multipart session and leaves both verified parts on disk. After reopening the staging directory, a second finish request uploads both parts in a new session. ElasticMQ delivers the scan request, and the test compares the stored object byte for byte.

This exercises an application retry with local emulators. It does not measure SDK backoff, emulate a network timeout or verify AWS behavior.

[Implementation](src/main/java/parcel/Transfers.java) · [Tests](src/test/java/parcel/RecoveryTest.java) · [Architecture](ARCHITECTURE.md) · [Benchmark](BENCHMARK.md) · [CI runs](https://github.com/MohitDesabathina/cloudparcel/actions/workflows/ci.yml)

[Regression test](https://github.com/MohitDesabathina/cloudparcel/blob/10821dbefde34faab1a6be2bc8b1904d4edab2d9/src/test/java/parcel/RecoveryTest.java#L18) · Restore a missing part and a corrupted part, then check the whole-file digest and the archived corrupt byte.

> **Project history.** Published on GitHub in December 2026. The commit history includes reconstructed milestones. [Development notes](STATUS.md) explain the dates and the scope of the tests.

## Local setup

Local single-user synthetic transfer lab. No AWS account, no deployment. Set JAVA_HOME to Temurin 21.0.13.1+2. Node 24.22.3 on PATH for CDK tests. setup.bat then run.bat. Open the CloudParcel loopback URL printed after startup. Stop with Ctrl+C. For offline setup restore .runtime/m.zip and locked .runtime/repo files before setup.bat offline. verify.bat fast runs local integration. verify.bat full adds benchmark and CDK Java synthesis to target/cdk.out. No AWS CLI required. pwsh -File release.ps1 checks clean packaging on Windows with Edge. Mac scripts sh setup.sh, sh run.sh and sh verify.sh fast or full are not runtime-verified.

Save the file code, size and content selection. Start a transfer. Pause between 5 MiB parts. To resume on another port enter the same three values and start again. Identical content maps to the existing transfer. Clean objects can receive a two-minute local download link. Restart invalidates existing links. A blocked marker or non-text byte fails the policy. No antivirus protection. Never use sensitive data. S3Mock and ElasticMQ assume all local clients are trusted and are accessible independently of application link checks.

Quota is 256 MiB logical content or 256 reservations per workspace including staging and rejected objects. Physical storage may exceed twice that size. No automatic purge. Keep the data directory on storage with sufficient space. If corrupted, stop writers, retain the original and restore a verified backup in a fresh folder. Docker mode pending.

## Multipart upload recovery
Inspect the integrity plan with GET /api/{id}/plan. Restore missing parts using the original file code and settings. A whole-file mismatch requires an explicit restart. POST /api/{id}/restart with X-Parcel local and X-Digest matching the reserved digest archives unfinished data before retry. Recovery storage is limited to 256 MiB and 4096 backups. Inspect archive usage before continuing.
