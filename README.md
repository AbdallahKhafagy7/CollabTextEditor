# Collaborative Plain Text Editor

A Java desktop application for real-time collaborative text editing. Multiple users
can edit the same document concurrently through a central Spring Boot server,
with a two-layer CRDT preserving deterministic conflict resolution.

This project was developed for **CMPS211 Advanced Programming Techniques** at
Cairo University.

## Highlights

- Real-time collaborative editing over WebSocket
- Block-level and character-level CRDTs
- Concurrent insert, delete, formatting, split, merge, and move operations
- Deterministic conflict resolution with tombstones and Lamport timestamps
- Editor and read-only viewer roles
- Cursor tracking and active-user presence
- SQLite persistence with CRDT snapshots
- Import/export, file management, sharing codes, and undo/redo
- Authorship visualization
- Collaborative Find and Replace All
- Offline convergence test harness

## Architecture

| Component | Responsibility |
| --- | --- |
| JavaFX client (`ui.EditorUI`) | Editor UI, local editing, cursor and presence display |
| Spring Boot server (`Server_DB_Init`) | WebSocket endpoint and central operation relay |
| `DocumentHub` | Document sessions, permissions, and server-side replicas |
| `BlockCRDT` | Ordered block structure and block operations |
| `CharacterCRDT` | Character operations and formatting inside each block |
| `DocumentReplica` | Replica state, out-of-order operation buffering, and snapshots |
| `DatabaseManager` | SQLite persistence of CRDT blocks, slots, and characters |

The client and server both use the same Java CRDT implementation. The server
relays operations and keeps a replica for each active document; clients apply
received operations locally.

For the detailed CRDT design, deterministic conflict rules, database schema, and
known limitations, see the [technical report](REPORT.md).

## Requirements

- JDK 17 or newer
- Maven 3.8 or newer
- Windows, macOS, or Linux

The application uses JavaFX 17, Spring Boot 3.2, Gson, and SQLite JDBC.

## Run the Application

Open a terminal in the repository root.

### 1. Start the server

```powershell
mvn spring-boot:run
```

The server starts on `localhost:8080` and exposes the WebSocket endpoint at
`/ws`.

### 2. Start a client

In a second terminal, build the project and generate the runtime classpath:

```powershell
mvn clean package
mvn dependency:build-classpath "-Dmdep.outputFile=target/classpath.txt"
java -cp "target/classes;$(Get-Content target/classpath.txt)" ui.EditorUI
```

The client expects the server at `localhost:8080`. To run more than one client,
open additional terminals and repeat the final `java` command.

### 3. Use the editor

- **Create New Session** creates a document and displays editor/viewer codes.
- Share the editor code with collaborators who should be able to edit.
- Share the viewer code with read-only collaborators.
- Use **Join Existing Session** to join with a code.
- Use **Open File** to browse persisted documents.

The server creates a local SQLite database named `collaborative_editor.db`.
Do not commit this database; it is generated runtime data.

## Validation

The Maven build compiles the application:

```powershell
mvn clean test
```

The repository also contains standalone CRDT and integration checks under
`tests/`. Build the application and classpath first:

```powershell
mvn clean package
mvn dependency:build-classpath "-Dmdep.outputFile=target/classpath.txt"
$cp = Get-Content target/classpath.txt
javac -cp "target/classes;$cp" -d target/custom-tests `
  tests/Step1Check.java tests/Step2Check.java `
  tests/Step4Check.java tests/Step6Check.java
```

Run each check:

```powershell
$cp = Get-Content target/classpath.txt
java -cp "target/custom-tests;target/classes;$cp" Step1Check
java -cp "target/custom-tests;target/classes;$cp" Step2Check
java -cp "target/custom-tests;target/classes;$cp" Step4Check
java -cp "target/custom-tests;target/classes;$cp" Step6Check
```

Run the randomized convergence harness:

```powershell
java -cp "target/classes;$cp" ConvergenceTest 1 30
```

The harness accepts a starting seed and a number of seeds. It verifies replica
convergence across randomized delay, reordering, duplication, and concurrent-edit
scenarios.

## Project Structure

```text
.
├── src/main/java/
│   ├── ConvergenceTest.java
│   ├── Server_DB_Init.java
│   ├── Database/
│   ├── Network/
│   ├── crdt/
│   └── ui/
├── src/main/resources/
├── tests/
├── pom.xml
└── REPORT.md
```

## Known Limitations

- Selections and Find/Replace matches do not span block boundaries.
- A block can temporarily exceed the preferred 10-line size after a merge or
  concurrent Enter operation.
- Incoming remote operations can appear above older local operations in the
  undo stack, so undoing a local edit after remote activity may require multiple
  `Ctrl+Z` presses.

These limitations are documented in the [technical report](REPORT.md).
