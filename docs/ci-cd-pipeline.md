# SimplxDMS CI/CD pipeline

This document explains the complete development and delivery pipeline for SimplxDMS: what starts it, what happens on the GitHub runner, how tests gate the Docker build, how images are tagged and published, and how the home server consumes them.

The pipeline is defined in [`.github/workflows/ci.yml`](../.github/workflows/ci.yml).

```text
GitHub event
    |
    v
test job: Maven verify
    |
    | only if tests succeed
    v
docker job: build, tag, attest, optionally publish
    |
    v
GHCR image consumed by compose.yaml
```

## 1. Events that start the pipeline

| Event | Tests | Docker build | Publish |
|---|---:|---:|---:|
| Pull request | Yes | Yes | No |
| Push to `master` | Yes | Yes | Yes |
| Push of a `v*.*.*` tag | Yes | Yes | Yes |
| Manual **Run workflow** | Yes | Yes | Yes |

Pull requests build the image only for validation. They do not receive registry credentials and cannot publish an image. This prevents unreviewed branch code from becoming a deployable image.

The repository currently uses `master` as its default branch. If that changes, update both the branch filter and the `latest` tag condition in [`.github/workflows/ci.yml`](../.github/workflows/ci.yml).

## 2. GitHub creates the runner

GitHub Actions starts a temporary Ubuntu runner for each job. The runner is isolated from the development machine and is discarded after the job finishes.

The jobs use least-privilege permissions:

- `contents: read` allows source checkout.
- `packages: write` allows the Docker job to publish to GitHub Container Registry.
- `attestations: write` and `id-token: write` allow build provenance attestation.

The Docker job logs in to GHCR only when the event is not a pull request.

## 3. The `test` job checks out the source

`actions/checkout` copies the exact commit that triggered the workflow onto the runner. This ensures that the tested source revision is the same revision used for packaging.

The Docker job checks out the source independently because GitHub jobs use separate runners. Files from the `test` job are not automatically available in the Docker job.

## 4. Java and Maven are prepared

`actions/setup-java` installs Temurin Java 21 and enables Maven dependency caching. The cache speeds up later runs by reusing downloaded dependencies; it does not change the source being tested.

## 5. Maven builds and tests the application

The test job runs:

```bash
mvn --batch-mode --update-snapshots verify
```

Maven performs the lifecycle described by [`pom.xml`](../pom.xml):

1. Reads the project and dependency definitions.
2. Resolves dependencies from Maven repositories.
3. Compiles the Java source using Java 21.
4. Copies application resources.
5. Compiles the test source.
6. Runs the JUnit tests through Surefire.
7. Completes the `verify` lifecycle.

`--batch-mode` makes Maven non-interactive. `--update-snapshots` allows Maven to check for updated snapshot dependencies.

If dependency resolution, compilation, or any test fails, the `test` job fails. The Docker job has `needs: test`, so no Docker packaging or publishing happens after a failed test job.

## 6. The Docker job waits for successful tests

After the test job succeeds, the Docker job checks out the same triggering commit and prepares Docker Buildx. Buildx is the builder used by the Docker GitHub Actions.

The build context is the repository root. Docker reads [`Dockerfile`](../Dockerfile) and the files included by that context.

## 7. The Dockerfile creates the runtime image

The Dockerfile is a multi-stage build:

```text
maven:3.9-eclipse-temurin-21
    - copies pom.xml and src/
    - builds the web JAR
    |
    v
eclipse-temurin:21-jre
    - creates the simplxdms user
    - copies only the finished JAR
    - starts java -jar /app/simplxdms.jar
```

The Maven/JDK build stage is not shipped to the server. The final image contains the JRE, the application JAR, and the runtime filesystem. Source code and build tools are therefore not part of the production container.

The final container:

- Runs as the non-root `simplxdms` user with UID 10001.
- Listens internally on port 8080.
- Stores persistent application data under `/data`.
- Starts with `java -jar /app/simplxdms.jar`.

The Maven test job is the quality gate. The Dockerfile then performs the packaging needed for the deployable image.

## 8. Docker metadata creates image tags

The metadata step builds tags and OCI labels for:

```text
ghcr.io/klemensmaentele/simplxdms
```

### Commit tags

Every non-pull-request build receives an immutable commit tag:

```text
ghcr.io/klemensmaentele/simplxdms:sha-<commit-sha>
```

This identifies exactly which source revision produced an image and supports rollback and debugging.

### The `latest` tag

Successful pushes to `master` additionally receive:

```text
ghcr.io/klemensmaentele/simplxdms:latest
```

The server follows this tag through [`compose.yaml`](../compose.yaml). It is convenient for this home-server deployment. Production systems often deploy an immutable version or digest instead.

### Version tags

When a Git tag such as `v1.4.0` is pushed, the workflow creates:

```text
ghcr.io/klemensmaentele/simplxdms:1.4.0
ghcr.io/klemensmaentele/simplxdms:1.4
```

The leading `v` is removed by the semantic-version metadata rule. These tags support controlled deployments.

## 9. Registry authentication and publishing

For pushes and version tags, the workflow logs in to GitHub Container Registry using the short-lived `GITHUB_TOKEN` supplied by GitHub Actions. No personal password is stored in the repository.

The Docker build action then:

1. Builds the Dockerfile.
2. Reuses and updates the GitHub Actions Docker layer cache.
3. Applies the calculated tags and labels.
4. Generates an SBOM describing software components in the image.
5. Generates build provenance describing how the image was built.
6. Pushes the image manifests and layers to GHCR.

For pull requests, the image is built with `push: false`, so it exists only on the temporary runner and is discarded after the job.

The GHCR package must be public if the home server should pull it without `docker login`. A private package is supported, but the server then needs a read-only GHCR token configured outside the repository.

## 10. What happens on the home server

The server has [`compose.yaml`](../compose.yaml) and a private `.env` copied from [`.env.example`](../.env.example). It does not need the Git repository, Maven, Java, or the Dockerfile.

When this command runs:

```bash
docker compose up -d
```

Compose performs these operations:

1. Reads `compose.yaml`.
2. Automatically loads `.env` from the same directory.
3. Replaces `${...}` expressions with values from `.env`.
4. Pulls `ghcr.io/klemensmaentele/simplxdms:latest` because `pull_policy: always` is configured.
5. Creates or replaces the application container if its image or configuration changed.
6. Creates the named `simplxdms_app_data` volume if necessary.
7. Publishes the configured host port only on `127.0.0.1` and maps it to container port 8080.
8. Starts the container with `restart: unless-stopped`.

The existing Caddy service handles public HTTPS and forwards requests to the configured local port. The Compose volume survives container replacement, so deploying a new image does not delete accounts or application data.

## 11. Updating the deployment

After a successful push to `master`:

1. GitHub Actions tests the commit.
2. The Docker image is built and pushed with a new SHA tag.
3. The `latest` tag is moved to the new image.
4. The operator runs `docker compose up -d` on the server.
5. Compose pulls the new `latest` image and restarts the application container.
6. The existing `simplxdms_app_data` volume is mounted into the new container.

To deploy a specific version, use a version tag such as `1.4.0` or an image digest instead of `latest`. That prevents a later `master` push from changing the deployed version unexpectedly.

## 12. Failure behavior

| Failure | Result |
|---|---|
| Maven dependency download fails | Test job fails; no Docker image is published. |
| Java compilation fails | Test job fails; no Docker image is published. |
| A unit test fails | Test job fails; no Docker image is published. |
| Dockerfile build fails | Docker job fails; no new image is published. |
| GHCR authentication fails | Docker job fails before publishing. |
| Image push fails | The workflow fails; the previous registry image remains available. |
| Server cannot reach GHCR | Compose cannot update the image; the existing container remains until the update succeeds. |
| Server configuration is invalid | Compose stops before starting or recreating the service; the data volume is not intentionally deleted. |

The pipeline does not automatically deploy to the server. Publishing and deployment are separate actions: CI creates a tested image, and the server operator runs Compose to consume it.

## 13. Running the same checks locally

Run the same Maven verification locally:

```bash
mvn --batch-mode --update-snapshots verify
```

Build the production image locally without publishing it:

```bash
docker build --tag simplxdms:local .
```

Validate Compose interpolation without starting anything:

```bash
docker compose config --quiet
```

Start the local Compose deployment using the private `.env`:

```bash
docker compose up -d
```

Do not commit `.env`; it may contain OAuth secrets and is ignored by [`.gitignore`](../.gitignore).

## 14. Changing the pipeline

When changing the pipeline, review these files together:

- [`.github/workflows/ci.yml`](../.github/workflows/ci.yml): events, permissions, test commands, tags, and publishing.
- [`Dockerfile`](../Dockerfile): build stages and runtime contents.
- [`compose.yaml`](../compose.yaml): image reference, runtime environment, ports, volumes, and restart behavior.
- [`.env.example`](../.env.example): documented deployment settings.
- [`docs/docker-home-server.md`](./docker-home-server.md): operator instructions.

If the default branch changes from `master`, update both the push branch filter and the condition that creates the `latest` tag. If the registry or image name changes, update both the workflow image name and the Compose image reference.
