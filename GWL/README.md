# Neo4j NanoTS Procedure

This project provides a read-only Neo4j procedure named `apoc.nanots.query` for querying [NanoTS](../nanots/README.md) time-series files from Cypher.

## Compatibility

- Java 21
- Neo4j `2026.04.x`
- Maven `3.9.4+`

The test suite uses Neo4j Harness `2026.04.0` and the Neo4j Java driver `6.0.4`.

## Build

```shell
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
./mvnw clean package
```

This produces:

```text
target/procedure-template-1.0.0-SNAPSHOT.jar
```

## Install Into Neo4j

These steps are for a self-managed Neo4j server.

1. Build the JAR with Maven.
2. Copy the JAR into the Neo4j `plugins` directory.
3. If you use a procedure allowlist, add `apoc.nanots.query` or `apoc.nanots.*`.
4. Make the NanoTS native library available to the Neo4j process with `NANOTS_LIBRARY_PATH` or `-Dnanots.library.path=...`.
5. Restart Neo4j.
6. Verify that the procedure is visible.

```shell
cp target/procedure-template-1.0.0-SNAPSHOT.jar $NEO4J_HOME/plugins/
```

```properties
# Only needed if you already use an allowlist
dbms.security.procedures.allowlist=apoc.nanots.query,apoc.nanots.*
```

```cypher
SHOW PROCEDURES YIELD name, signature
WHERE name = 'apoc.nanots.query'
RETURN name, signature;
```

For operational background on custom code and plugin loading, see:

- [Neo4j Java Reference: Customized code](https://neo4j.com/docs/java-reference/current/extending-neo4j/customized-code/)
- [Neo4j Operations Manual: Securing extensions](https://neo4j.com/docs/operations-manual/current/security/securing-extensions/)
- [Neo4j Operations Manual: Docker plugins](https://neo4j.com/docs/operations-manual/current/docker/plugins/)

## `apoc.nanots.query`

`apoc.nanots.query` uses the NanoTS C API through JNA, so Neo4j must be able to load the NanoTS shared library at runtime.

Supported configuration:

- `NANOTS_LIBRARY_PATH=/absolute/path/to/libnanots.dylib`
- `NANOTS_LIBRARY_PATH=/absolute/path/to/libnanots.so`
- `-Dnanots.library.path=/absolute/path/to/nanots.dll`

When running from this repository, the procedure also auto-discovers common local build outputs under `../nanots/build/`.

```cypher
CALL apoc.nanots.query(filePath, streamTag, startTimestamp, endTimestamp, limit)
YIELD streamTag, timestamp, blockSequence, flags, payloadSize, metadata, payloadBase64
RETURN streamTag, timestamp, blockSequence, flags, payloadSize, metadata, payloadBase64
```

Arguments:

- `filePath`: absolute or Neo4j-accessible path to the `.nts` file
- `streamTag`: NanoTS stream name to query
- `startTimestamp`: optional inclusive lower bound
- `endTimestamp`: optional inclusive upper bound
- `limit`: optional maximum number of frames to return

Return columns:

- `streamTag`: the queried stream tag
- `timestamp`: frame timestamp from NanoTS
- `blockSequence`: NanoTS block sequence for the frame
- `flags`: stored frame flags as an unsigned integer
- `payloadSize`: payload size in bytes
- `metadata`: stream metadata associated with the frame
- `payloadBase64`: raw frame payload encoded as Base64

Example:

```cypher
CALL apoc.nanots.query(
  '/data/timeseries/sensors.nts',
  'sensor/temperature/room-a',
  1779782400000,
  1779785700000,
  100
)
YIELD timestamp, flags, metadata, payloadBase64
RETURN timestamp, flags, metadata, payloadBase64
ORDER BY timestamp;
```

## Example Sensor Dataset

Generate the bundled demo dataset:

```shell
./scripts/generate-nanots-sensor-example.sh
```

That command creates these files by default:

- `neo4j/data/timeseries/sensors.nts`
- `neo4j/data/timeseries/sensors.db`
- `neo4j/data/timeseries/sensors.manifest.json`

The generated dataset contains four streams sampled every 5 minutes from `2026-05-26T08:00:00Z` through `2026-05-26T08:55:00Z`:

- `sensor/temperature/room-a`
- `sensor/humidity/room-a`
- `sensor/pressure/room-a`
- `sensor/co2/lab-1`

Query example:

```cypher
CALL apoc.nanots.query(
  '/data/timeseries/sensors.nts',
  'sensor/temperature/room-a',
  1779782400000,
  1779785700000,
  10
)
YIELD streamTag, timestamp, flags, payloadSize, metadata, payloadBase64
RETURN streamTag, timestamp, flags, payloadSize, metadata, payloadBase64
ORDER BY timestamp;
```

The decoded payloads for the first three temperature readings correspond to:

- `{"streamTag":"sensor/temperature/room-a","sensorKind":"temperature","unit":"celsius","location":"room-a","value":21.4,"quality":"ok","capturedAt":"2026-05-26T08:00:00Z"}`
- `{"streamTag":"sensor/temperature/room-a","sensorKind":"temperature","unit":"celsius","location":"room-a","value":21.6,"quality":"ok","capturedAt":"2026-05-26T08:05:00Z"}`
- `{"streamTag":"sensor/temperature/room-a","sensorKind":"temperature","unit":"celsius","location":"room-a","value":21.8,"quality":"ok","capturedAt":"2026-05-26T08:10:00Z"}`

An anomaly example:

```cypher
CALL apoc.nanots.query(
  '/data/timeseries/sensors.nts',
  'sensor/co2/lab-1',
  1779782400000,
  1779785700000,
  20
)
YIELD timestamp, flags, payloadBase64
WHERE flags <> 0
RETURN timestamp, flags, payloadBase64;
```

## Detailed TODO: Run The Combined System

Use this checklist when you want the full stack working together:

1. NanoTS native library
2. custom Neo4j plugin JAR
3. Neo4j server
4. one or more NanoTS data files

### Option A: Run Neo4j Natively On Your Host

- [ ] Install prerequisites:
  - Java 21
  - CMake 3.14+
  - a C/C++ toolchain
  - Neo4j `2026.04.x`
- [ ] Verify Java 21 is active before building:

```shell
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
java -version
```

- [ ] Build the NanoTS shared library for your host OS:

```shell
cd ../nanots
cmake -S . -B build -DCMAKE_BUILD_TYPE=Release
cmake --build build --config Release
```

- [ ] Confirm the shared library exists:
  - macOS: `../nanots/build/libnanots.dylib`
  - Linux: `../nanots/build/libnanots.so`
  - Windows: `../nanots/build/Release/nanots.dll` or `../nanots/build/nanots.dll`

- [ ] Build the Neo4j plugin JAR:

```shell
cd ../GWL
./mvnw clean package
```

- [ ] Copy the packaged plugin into your Neo4j plugins directory:

```shell
cp target/procedure-template-1.0.0-SNAPSHOT.jar $NEO4J_HOME/plugins/
```

- [ ] Point Neo4j at the NanoTS shared library:
  - set `NANOTS_LIBRARY_PATH` in the Neo4j process environment
  - or add `-Dnanots.library.path=/absolute/path/to/libnanots...` to Neo4j JVM options

- [ ] Make your NanoTS files available to Neo4j:
  - keep the `.nts` file and its companion `.db` file together
  - choose a location Neo4j can read, such as `/absolute/path/to/timeseries/sensors.nts`

- [ ] Generate the example sensor dataset if you want a ready-made file:

```shell
./scripts/generate-nanots-sensor-example.sh /absolute/path/to/timeseries/sensors.nts
```

- [ ] If you use a procedure allowlist, add the custom procedure:

```properties
dbms.security.procedures.allowlist=apoc.nanots.query,apoc.nanots.*
```

- [ ] Restart Neo4j.

- [ ] Verify the procedure loaded:

```cypher
SHOW PROCEDURES YIELD name, signature
WHERE name = 'apoc.nanots.query'
RETURN name, signature;
```

- [ ] Run the NanoTS smoke test:

```cypher
CALL apoc.nanots.query(
  '/absolute/path/to/timeseries/sensors.nts',
  'sensor/temperature/room-a',
  1779782400000,
  1779785700000,
  10
)
YIELD timestamp, flags, payloadSize, metadata, payloadBase64
RETURN timestamp, flags, payloadSize, metadata, payloadBase64
ORDER BY timestamp;
```

### Option B: Run Neo4j Through This Repo's Docker Compose Setup

- [ ] Build a Linux NanoTS shared library that matches the Neo4j container architecture.
  - This repo's compose file defaults to `linux/arm64/v8`.
  - Even on macOS, the container needs a Linux `.so`, not a macOS `.dylib`.
  - The easiest path is the Docker-based helper script below.

- [ ] Build NanoTS with the Docker helper:

```shell
./scripts/build-nanots-for-docker.sh
```

- [ ] If you need a different container architecture, pass it explicitly:

```shell
./scripts/build-nanots-for-docker.sh --platform linux/amd64
```

- [ ] Confirm the script produced `neo4j/plugins/libnanots.so`.

- [ ] Package the plugin JAR into this repo's mounted plugins directory:

```shell
./scripts/package-apoc-for-docker.sh
```

- [ ] Place your NanoTS data files under the mounted Neo4j data directory.
  - Example host paths:
    - `neo4j/data/timeseries/sensors.nts`
    - `neo4j/data/timeseries/sensors.db`
  - Inside the container these become:
    - `/data/timeseries/sensors.nts`
    - `/data/timeseries/sensors.db`

- [ ] Generate the example dataset directly into the mounted data directory if you want a ready-made demo:

```shell
./scripts/generate-nanots-sensor-example.sh "${PWD}/neo4j/data/timeseries/sensors.nts"
```

- [ ] Start Neo4j with the NanoTS library path injected:

```shell
docker compose run --service-ports \
  -e NANOTS_LIBRARY_PATH=/plugins/libnanots.so \
  neo
```

- [ ] In a second terminal, verify the procedure loaded:

```shell
cypher-shell -a bolt://localhost:7687 "SHOW PROCEDURES YIELD name WHERE name = 'apoc.nanots.query' RETURN name"
```

- [ ] Run the NanoTS smoke test against the mounted data files:

```cypher
CALL apoc.nanots.query(
  '/data/timeseries/sensors.nts',
  'sensor/temperature/room-a',
  1779782400000,
  1779785700000,
  10
)
YIELD timestamp, flags, payloadSize, metadata, payloadBase64
RETURN timestamp, flags, payloadSize, metadata, payloadBase64
ORDER BY timestamp;
```

- [ ] If you want to keep using `docker compose up` instead of `docker compose run`, add `NANOTS_LIBRARY_PATH=/plugins/libnanots.so` to the service environment in [docker-compose.yml](/Users/rictomm/_Projects/hygraph/GWL/docker-compose.yml:1) first.

### Notes

- `apoc.nanots.query` is read-only. Creating or updating `.nts` files still happens outside Neo4j.
- `./scripts/generate-nanots-sensor-example.sh` creates a deterministic demo dataset with four streams and a manifest file so everyone on the team gets the same sample inputs.
- NanoTS metadata lives in the companion `.db` file, so shipping only the `.nts` file is not enough.
- When the procedure fails to load the native library, the first thing to verify is OS and architecture compatibility between Neo4j and `libnanots`.

## Development

Run the full test suite locally with:

```shell
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
./mvnw test
```

## License

Apache License V2, see `LICENSE`.
