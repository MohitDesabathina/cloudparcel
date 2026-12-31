# Transfer lifecycle
Spring Boot API on loopback. GET /api lists metadata. Mutations require X-Parcel set to local. POST /api with bytes and lowercase hex SHA-256 digest reserves an ID. PUT /api/{id}/{part} uses zero-based sequential part numbers, raw bytes and X-Digest. Only the final chunk may be short. POST /api/{id}/finish checks each part and uploads a multipart object through the AWS SDK. POST /api/{id}/link issues a URL for a clean object. GET /fetch/{id} verifies HMAC, expiration, state and content digest. Never log signed URLs.

Synchronized operations and an OS lock serialize staging updates. Files are synced before atomic replacement. Power-loss durability of directory entries is unverified. S3 transfer occurs after staging, so an emulated multipart failure retries the entire local S3 phase. Incomplete uploads can leave temporary objects. Publish queued state before SQS dispatch, replay on restart and acknowledge after scan state is stored. Repeated events skip terminal objects. Policy checks printable ASCII and a synthetic rejection marker. Processing counts lines. Digest mismatch prevents serving. Full object reads favor simplicity over large transfers. Java heap needs room for several 64 MiB buffers.

## CDK scope and cost
InfrastructureTest uses CDK App.synth locally with S3 private versioned bucket, SQS with dead-letter queue, Lambda metadata checker and ECS task definition with image parameter. This is an assertion-tested design, not an operational cloud deployment. Network, running service and production scanner omitted.

Local AWS spend $0. Illustrative us-east-1 monthly compute for 30 days at 0.25 vCPU and 0.5 GB continuously is 2,592,000 × (0.25 × 0.000011244 + 0.5 × 0.000001235) ≈ $8.89 using [Fargate example rates](https://aws.amazon.com/fargate/pricing/). 10,000 metadata invocations at 128 MiB and 1 second add about $0.023 before free tiers using [Lambda pricing](https://aws.amazon.com/lambda/pricing/). Excludes S3, queue operations, network, IP addresses and logs. This is a compute-only estimate.

## Where a retry resumes

```mermaid
flowchart LR
    A[Browser] -->|Part and SHA-256| B[Local staging]
    B --> C{Integrity plan}
    C -->|Repair a part| B
    C -->|Whole file verified| D[S3Mock multipart upload]
    D --> E[Persist Queued state]
    E --> F[ElasticMQ message]
    F --> G[Worker reads object and checks policy]
    G --> H[Persist Clean or Rejected]
    H --> I[Delete queue message]
```

[Transfers](src/main/java/parcel/Transfers.java) accepts a repeated part only if its digest matches the stored one. While the upload is open, a retry can replace missing or damaged bytes. A whole-file mismatch needs an explicit restart. The restart preserves the earlier manifest and staged parts within the recovery quota.

[LocalCloud](src/main/java/parcel/LocalCloud.java) starts a new multipart operation for the storage phase and attempts to abort a failed one. Resuming the browser upload reuses local parts. It cannot resume an earlier SDK upload ID. A second finish request in the queued state can send another message, so the scanner checks the stored state before processing.
