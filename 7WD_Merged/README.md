# 7WD — merged Java implementation

This is the consolidated source tree. It uses one shared protocol implementation for lobby and game traffic, rather than mixing the older `type|payload` serializer / message-ID ACK transport with the newer session-aware transport.

## Requirements

- JDK 16 or newer
- IntelliJ IDEA or another Java IDE
- UDP broadcast enabled on the local network for automatic lobby discovery

## Project layout

```text
src/
  Peer.java                 Application entry point
  ceremony/                 Commit/reveal randomness and deterministic assignment
  data/                     Card, wonder, and CSV database models
  lobby/                    UDP presence, roster, start vote, manifest
  network/                  Reliable UDP transport and message tracking
  protocol/                 Message types, binary message, serializer
  session/                  Per-peer session and handshake state
resources/                  Place age1.csv, age2.csv, age3.csv, guilds.csv, wonders.csv here
 tests/                     Standalone transport integration test
```

## Compile

From the project root:

```bash
mkdir -p build
javac -encoding UTF-8 -d build $(find src -name "*.java")
```

On Windows PowerShell, use:

```powershell
New-Item -ItemType Directory -Force build | Out-Null
$files = Get-ChildItem src -Recurse -Filter *.java | ForEach-Object { $_.FullName }
javac -encoding UTF-8 -d build $files
```

## Run

Start each peer in a separate terminal on the same LAN. Use the same room code and lobby port, and unique game ports / display names:

```bash
java -cp build Peer Alice ROOM-42 5001 6000 --verbose
java -cp build Peer Bob ROOM-42 5002 6000 --verbose
java -cp build Peer Carol ROOM-42 5003 6000 --verbose
```

Commands:

- `/roster` — show discovered lobby peers
- `/start` — propose starting; the roster must agree unanimously
- `/sessions` — show manifest IDs, handshake, seat, wonder, and status
- `/ring` — show the derived ring assignment once ready
- `/send <peerId> <message>` — direct message after lobby closure
- `/group <message>` — send a group message
- `/verbose on` and `/verbose off` — toggle packet-level logs
- `/quit` — stop the peer

The lobby requires at least three participants, as enforced by the current game code. The `peerId` accepted by `/send` is the numeric manifest peer ID displayed by `/sessions`, not the lobby's random discovery ID.

## Card data

The `CardDatabase` loader expects these CSV files under `resources/`:

- `age1.csv`
- `age2.csv`
- `age3.csv`
- `guilds.csv`
- `wonders.csv`

The Java source files were supplied, but the CSV data files were not part of this merge upload. Add the professor-provided/exported CSV files before relying on card counts, wonder details, or deck sizes. If they are absent, the peer warns and continues without loaded card data.

## Architecture decisions in this merge

1. The newer session-aware `Message` format is canonical. The older pipe-delimited `MessageSerializer` was replaced because it cannot carry session ID, sender manifest ID, sequence number, ACK number, or flags required by the game transport.
2. The newer `ReliableUDPTransport` is canonical. The older message-ID/ACK implementation and its old `PacketType`, `PendingMessage`, and `ReceivedMessage` formats are not mixed into the game transport.
3. The lobby manager and peer info model were upgraded to the API expected by the game lobby's manifest and unanimous start-vote flow.
4. The simple `UdpPeer` is intentionally not part of the game runtime. It is an isolated raw-UDP demonstration and does not implement the 7WD protocol.
5. `RandomnessManager` is not used alongside `RandomnessCeremony`; the ceremony is the integrated commit/reveal implementation. Keeping both active would create two competing randomness flows.

## Important limitations / verification still needed

- This merge compiles with the installed JDK in the build environment. It has not been validated across multiple physical computers or firewalled networks.
- UDP broadcast behavior depends on network configuration; some Wi-Fi networks isolate clients or block broadcast packets.
- The current lobby uses periodic presence plus unanimous start acknowledgments. A production implementation should bind acknowledgments to a proposal nonce/epoch and revalidate the roster throughout the vote to reduce stale-vote/race cases.
- The current transport uses a fixed retransmission timeout and retry limit. Confirm these values against the professor's authoritative RFC 7WD-1 before describing them as protocol-mandated.
- The game flow currently reaches randomness/ring/deck setup. Full card effects, trading, age progression, scoring, and consensus-based disconnect handling still require implementation and testing.
- Do not describe prototype packet header details or timeout values as official RFC details unless the RFC explicitly specifies them.

## AI-use disclosure

This merged project was assembled and checked with AI assistance. The team should review every file, test the behavior, and update its required AI disclosure and work-distribution matrix accurately before submission.
