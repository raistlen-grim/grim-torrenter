# GrimTorrenter

A self-hosted BitTorrent client with a web UI, shipped as a single Docker container. The
BitTorrent protocol is implemented directly in Java rather than wrapping an existing client.

> **Test build.** This is an early release for testers. Expect rough edges, read
> [Known limitations](#known-limitations) before reporting a bug, and don't rely on it as your
> only copy of anything. Stored settings and state may not carry over between test builds.

**Contents:** [Quick start](#quick-start) · [Using it](#using-it) ·
[Fitting it to your setup](#fitting-it-to-your-setup) (permissions, VPN, internet) ·
[Sonarr, Radarr or Scryer](#using-it-with-sonarr-radarr-or-scryer) ·
[Known limitations](#known-limitations) · [Reporting a problem](#reporting-a-problem) ·
[Upgrading](#upgrading) · [Development](#development)

## What it does

- Add torrents by `.torrent` file, magnet link, drag and drop, or a watched folder.
- Peer discovery through trackers (HTTP and UDP), DHT, peer exchange and local discovery.
- TCP and µTP transports, protocol encryption, incoming connections.
- Per-file priorities and skipping, labels with filtering, seeding limits (ratio and time).
- Global and per-torrent speed limits, with a daily schedule.
- IP blocklist and SOCKS5 proxy support.
- Live web UI that works on a phone as well as a desktop: an inbox of what needs you, the
  library, a page per torrent (files, peers, sources, pieces, speed), an engine page with
  health checks, and an activity log. Light and dark themes.
- Optional password protection for the UI and API.
- Works as a download client for Sonarr, Radarr and Scryer, which connect to it as if it were
  qBittorrent.
- A REST API and WebSocket feed that the UI itself is built on.

## Quick start

The image is published at `ghcr.io/raistlen-grim/grim-torrenter`, so there is nothing to build.
Make a folder for it, create the three data folders, then start it with either plain Docker or
Docker Compose. Both examples run the same thing.

```sh
mkdir grimtorrenter && cd grimtorrenter
mkdir -p data/downloads data/config data/watch
```

Create the data folders yourself, as above. If Docker has to create them they end up owned by
root, and the app, which does not run as root, can't write to them.

### With Docker

```sh
docker run -d \
  --name grimtorrenter \
  --restart unless-stopped \
  -e PUID=1000 \
  -e PGID=1000 \
  -e GRIMTORRENTER_LISTEN_PORT=6881 \
  -p 8080:8080 \
  -p 6881:6881/tcp \
  -p 6881:6881/udp \
  -v "$(pwd)/data/downloads:/app/downloads" \
  -v "$(pwd)/data/config:/app/config" \
  -v "$(pwd)/data/watch:/app/watch" \
  ghcr.io/raistlen-grim/grim-torrenter:latest
```

### With Docker Compose

Save this as `docker-compose.yml` in the same folder:

```yaml
services:
  grimtorrenter:
    image: ghcr.io/raistlen-grim/grim-torrenter:latest
    container_name: grimtorrenter
    restart: unless-stopped
    environment:
      PUID: "1000"
      PGID: "1000"
      GRIMTORRENTER_LISTEN_PORT: "6881"
    ports:
      - "8080:8080"
      - "6881:6881/tcp"
      - "6881:6881/udp"
    volumes:
      - ./data/downloads:/app/downloads
      - ./data/config:/app/config
      - ./data/watch:/app/watch
```

then start it:

```sh
docker compose up -d
```

Either way, open <http://localhost:8080>. From another device, use this machine's address in
place of `localhost`. The first page you see is the Inbox, which will say "Nothing needs you."

### What to change

Both examples run as they stand. These are the values you may want to change, and why; they
are the same in each.

| Value | Change it when | Why |
|---|---|---|
| `PUID` / `PGID` | Your user's ids aren't 1000 (`id -u` and `id -g` tell you). | The app runs as this user and group, so the files it downloads belong to you rather than to root, and it can write to folders you own. |
| `data/downloads` | You want downloads somewhere else, such as a media disk. | Where downloaded data goes. Change only the part before the colon; that is the folder on your machine. |
| `data/config` | You keep app settings in one place. | The app's settings and its record of your torrents. Keep this folder to keep your torrents across upgrades. |
| `data/watch` | You want to use the watch folder. | A `.torrent` or `.magnet` file dropped here is added automatically, once the watch folder is switched on in Settings. |
| `8080:8080` | Port 8080 is already in use on your machine. | Where the web UI is reached. Change only the first number: `8087:8080` puts it on <http://localhost:8087>. |
| `6881`, all five | Your network throttles 6881, or the port is taken. | The BitTorrent port. `GRIMTORRENTER_LISTEN_PORT` is the port the app tells other peers to connect to, and the two `6881:6881` port mappings are what lets them in, so every one of the five must be the same number. |
| `:latest` | You want to stay on one build. | `latest` moves to the newest build each time you pull. A version number, as shown at the bottom of every page (`:0.16.0`), stays put until you change it. |

If you cloned the repository instead, its `docker-compose.yml` is the Compose example with each
of these values read from a `.env` file; `.env.example` lists them.

### After the first start

1. **Open the Engine page.** It checks that the folders are writable, shows whether
   any incoming connection has been received, and tells you which build is running. Anything
   marked *Not working* comes with the fix.
2. **Forward the BitTorrent port** on your router to this machine, TCP and UDP. Without it you
   can still download, but fewer peers can reach you. Some networks throttle port 6881; if DHT
   stays empty, try another port. If this machine's traffic goes through a VPN, forwarding the
   port on your router does nothing: see [Running behind a VPN](#running-behind-a-vpn).
3. **Set a password before exposing it beyond your own network.** Settings → Security: set a
   password, then turn on *Require a password*. It is off by default, and while it is off anyone
   who can reach the page has full control.
4. **Add something.** Press **Add torrent**; see [Using it](#using-it) for the rest.

## Using it

The app has six places. On a wide screen they are across the top; on a phone, Inbox, Library and
Engine are in the bar at the bottom, with Activity, Settings and *Log out* behind **More**. The
current download and upload speeds are always in the header, next to **Add torrent**.

| Place | What it is for |
|---|---|
| **Inbox** | The home page: what needs you, and what has finished. |
| **Library** | Every torrent, one line each. |
| **Add torrent** | Add `.torrent` files and magnet links. |
| **Engine** | Whether the app itself is healthy, and how busy it is. |
| **Activity** | A log of what has happened. |
| **Settings** | Everything you can change. |

### Adding a torrent

Press **Add torrent**. Drop `.torrent` files anywhere on that page or use *Choose files*, and
paste magnet links into the box, one per line. You can mix both and add as many as you like at
once. Everything you have lined up is listed under *Ready to add*, where *Leave out* removes a
file again. If you have made any labels, you can pick one to put on everything you are adding.
Switch on *Add paused* to put them in the Library without starting them; resume them there when
you are ready.

Something already in your library is reported as such, not added twice. A magnet link has
no name or size until a peer sends the torrent's details; until then it reads "Waiting for a peer
to send the torrent details."

You can also switch on the watch folder (Settings → Watch folder) and drop `.torrent` or
`.magnet` files into `data/watch`.

### The Inbox

The Inbox opens first, and when all is well it says "Nothing needs you." It lists two kinds of
thing, and **Inbox** in the menu shows a count for each.

**Things that need you.** Each says what is wrong and offers the buttons that fit:

- a torrent stopped by an error, or with files missing from disk;
- a download that has got nowhere for 30 minutes, with the reason (no peers, nobody has the
  pieces you still need, peers connected but nothing arriving);
- the app can't reach the network at all, which is what a dropped VPN looks like;
- one of the Engine page's checks is not working, such as a folder it can't write to;
- a magnet link or a watch folder file that could not be added.

Most of these clear by themselves once the problem is gone. One about something that is over,
such as a magnet link that could not be added, has a *Dismiss* button instead. A single tracker
failing is normal and never appears here; you can see it on the torrent's page.

**Finished.** Each download that completes is listed with where its files are and what happens
next: "Seeding until it reaches ratio 2.", "Seeding with no limit, until you stop it.", and so
on. From there you can *Stop seeding*, *Keep seeding with no limit*, *Open the torrent*, *Remove, keep
the files*, or *Dismiss* the notice. A notice goes by itself after 7 days, except for a torrent
still seeding with no limit, which stays until you deal with it. That is deliberate: it is what
stops a torrent uploading for weeks without you noticing.

If Sonarr, Radarr or a similar app adds your downloads and removes them itself, Settings →
Inbox can leave those out of the finished list.

### The Library

One line per torrent, with a sentence saying what it is doing: "Downloading at 2.1 MB/s from 14
peers. 6 minutes left.", "Seeding. Nobody is downloading it right now.", "Paused at 40%." A
sentence in the warning colour means the torrent is not getting anywhere.

Search by name or label, sort, and narrow the list by state (*Errors*, *Downloading*, *Seeding*,
*Paused*) or by label. Tick one or more torrents, or *Select all shown*, and a bar appears with
*Pause*, *Resume*, *Labels* and *Remove…* for all of them. Press a torrent to open its page.

### A torrent's page

At the top: the same sentence, **Pause** or **Resume**, *Look for more peers*, and a **More**
menu with *Copy magnet link*, *Check the files again*, *Remove, keep the files* and *Remove and
delete the files…*. *Add a label* or *Change labels* sits under the name. You can make a new
label there; renaming and deleting labels is in Settings → Labels.

If a torrent's files have gone from disk, say because you moved them once it finished, the two
buttons become *Remove from the library* and *Check the files again* (which downloads them
again).

Below that:

- **Progress and figures**: speeds, a strip showing which pieces have arrived, size, ratio,
  the limits in force, and where the files are. The location is given inside the downloads
  folder ("Files are in the downloads folder, under `Some Torrent`"), because in Docker the
  app only knows that folder by its name inside the container. To see the whole path, tell it
  what the folder is called on your side in Settings → Appearance → *Downloads folder, as you
  see it* (for the compose file above, the full path to `data/downloads`). That setting only
  changes what is shown; it moves nothing.
- **Speed**: a graph over the last minute or the last hour.
- **Where peers come from**: each tracker with its status, plus DHT and the other sources.
- **Files**: each file with its progress and a priority: *High*, *Normal*, *Low* or *Skip*.
  *Skip* means the file is not downloaded.
- **Peers**: who you are connected to.
- **Limits for this torrent**: its own speed limits, connection count, and when to stop
  seeding. Each can follow the setting for all torrents, have its own value, or have no limit.

### The Engine page

The heading sums it up in one sentence. Under it are live figures (speeds and any limit on
them, free disk space, lifetime ratio), a throughput graph for the last minute, 2 hours or 7
days, and every health check with its state: *Healthy*, *Worth a look*, *Not working* or *Off*.
A check that is not working says how to fix it. This is the page to look at when something
seems wrong, and the one to screenshot for a bug report.

### Activity

What has happened, newest first, grouped by day: torrents added, finished and removed, seeding
limits reached, errors, trackers that stopped answering, magnet links that gave up. Settings →
Activity sets how long it is kept.

### Settings

Nothing changes until you press **Save**. Most settings then apply at once, and the ones that
need a restart say so.

| Group | What is in it |
|---|---|
| Appearance | Light or dark theme, or follow the system. What your downloads folder is called outside the app, so paths are shown in full. |
| Speed limits | Download and upload limits, and different limits between two times each day. |
| Seeding | Stop seeding at a ratio, after a time, or both. Applies to every torrent that has no limit of its own. |
| Labels | Make, rename and delete labels. Deleting one takes it off every torrent; the torrents stay. |
| Network | Incoming connections, encryption, connections per torrent, DHT, local discovery, µTP. |
| Proxy | A SOCKS5 proxy. |
| Blocklist | A list of IP ranges never to connect to, from a file or a web address. |
| Watch folder | Add files dropped into the watch folder. |
| Magnet links | How long to keep trying to fetch a magnet link's details. |
| Inbox | Leave downloads added by other apps out of the finished list. |
| Activity | How long the activity log is kept. |
| Security | The password, how long a login lasts, and API keys. |

## Fitting it to your setup

### Folder permissions

The app runs as `PUID:PGID`, not root. It takes ownership of the config folder itself, but it
never changes ownership of your downloads or watch folders, because other software often shares
them. If it can't write to one, the container log and the Engine page both say so. Fix it on the
host:

```sh
sudo chown -R 1000:1000 ./data/downloads
```

or set `PUID`/`PGID` to the user that already owns the folder.

### Running behind a VPN

**The simplest way is a VPN container, with GrimTorrenter using its network.** Only the torrent
client's traffic then goes through the VPN; everything else on the machine (a media server, say)
keeps using the normal connection, and if the VPN drops, the VPN container blocks the traffic
rather than letting it out on your own address. [gluetun](https://github.com/qdm12/gluetun)
supports most VPN providers. With NordVPN over WireGuard:

```yaml
services:
  gluetun:
    image: qmcgaw/gluetun:v3
    container_name: gluetun
    restart: unless-stopped
    cap_add:
      - NET_ADMIN
    devices:
      - /dev/net/tun:/dev/net/tun
    environment:
      VPN_SERVICE_PROVIDER: nordvpn
      VPN_TYPE: wireguard
      WIREGUARD_PRIVATE_KEY: "${NORDVPN_WIREGUARD_PRIVATE_KEY}"
      SERVER_COUNTRIES: "Netherlands"
    ports:
      # GrimTorrenter's web UI. It goes here, not on grimtorrenter, because the two share
      # gluetun's network. Change only the first number to use another port.
      - "8080:8080"
    healthcheck:
      # Time for the VPN to connect before gluetun counts as unhealthy. Without it, a
      # connection that takes more than a few seconds stops grimtorrenter from starting.
      start_period: 2m

  grimtorrenter:
    image: ghcr.io/raistlen-grim/grim-torrenter:latest
    container_name: grimtorrenter
    restart: unless-stopped
    network_mode: "service:gluetun"
    depends_on:
      gluetun:
        condition: service_healthy
        # Restart GrimTorrenter whenever Compose restarts gluetun. Needs Docker Compose 2.17+.
        restart: true
    environment:
      PUID: "1000"
      PGID: "1000"
      GRIMTORRENTER_LISTEN_PORT: "6881"
    volumes:
      - ./data/downloads:/app/downloads
      - ./data/config:/app/config
      - ./data/watch:/app/watch
```

- **The key** goes in a `.env` file next to the Compose file, which Compose reads automatically:
  `NORDVPN_WIREGUARD_PRIVATE_KEY=...`. For NordVPN, generate an access token in your Nord
  Account (NordVPN → *Set up NordVPN manually*), then
  `curl -s -u token:<TOKEN> https://api.nordvpn.com/v1/users/services/credentials | jq -r .nordlynx_private_key`.
  Other providers need other settings; gluetun's wiki lists them.
- **There is no BitTorrent port mapping**, because a VPN without port forwarding can't pass
  incoming connections anyway; see [Known limitations](#known-limitations).
- **Turn off any VPN client on the machine itself**, or gluetun's connection runs inside it and
  may be blocked by it.
- **If `docker compose up -d` fails with "container gluetun is unhealthy"**, the VPN took longer
  to connect than `start_period` allows. Run it again once `docker ps` shows gluetun as
  healthy, and raise `start_period`. If gluetun never becomes healthy, `docker logs gluetun`
  says why.
- **GrimTorrenter has to restart whenever gluetun does.** It uses gluetun's network, and a
  restarted gluetun has a new one; GrimTorrenter is left on the old, dead one, and every tracker
  fails with "Could not resolve ... host". `restart: true` above handles restarts made through
  Compose (`docker compose restart gluetun`, or `docker compose up -d` after pulling a new
  image). It does not act when something else restarts gluetun: a crash, a reboot of the
  Docker service, or an updater that replaces the container itself. If the Engine page's
  *Trackers* row says none are answering after one of those, recreate the two together:
  `docker compose up -d --force-recreate`.

To check it's working, both of these should print the VPN's address, not yours:

```sh
docker logs gluetun | grep -i "public ip"
docker exec grimtorrenter wget -qO- https://ifconfig.me/ip; echo
```

#### A VPN on the machine itself

**If the VPN runs on the same machine as Docker, the container may not be able to reach the
internet at all.** Some VPN clients don't pass on traffic from Docker's own network (NordVPN on
Linux is one); the machine itself works normally, but every torrent stays at 0 peers. The
Engine page's *Trackers* row warns that none are answering, and each torrent's page shows
its trackers timing out. To check, compare the machine with the container:

```sh
curl -sS -o /dev/null -w "host: %{http_code}\n" https://example.com/
docker exec grimtorrenter wget -q -T 10 -O /dev/null https://example.com/ && echo "container: ok" || echo "container: failed"
```

If the host answers and the container fails, either switch to a VPN container as above, or run
the container on the host's network so its traffic goes through the VPN like any other
program's. The host's network is simpler to set up, but the VPN client then also carries (and
can block) every other service on the machine. In the Compose file, add
`network_mode: host` and remove the `ports:` lines. Port mappings don't apply on the host's
network, so the web UI is on the port the app itself listens on, 8080. To use another, set it
with `QUARKUS_HTTP_PORT` and point the health check at it too:

```yaml
    network_mode: host
    environment:
      # ... PUID, PGID and GRIMTORRENTER_LISTEN_PORT as before, plus:
      QUARKUS_HTTP_PORT: "8087"
    healthcheck:
      test: ["CMD-SHELL", "wget -q -O /dev/null http://127.0.0.1:8087/api/system/healthz || exit 1"]
      interval: 30s
      timeout: 5s
      start_period: 40s
      retries: 3
```

With plain Docker, use `--network host` in place of the three `-p` options (and
`-e QUARKUS_HTTP_PORT=8087` if needed). The app then uses ports 8080 (or yours) and 6881 on the
machine directly, so nothing else there may use them.

Even when it works, a VPN usually means no incoming connections; see
[Known limitations](#known-limitations).

### Exposing it to the internet

A password alone is not enough: over plain HTTP it can be intercepted. Put a reverse proxy that
terminates TLS (Caddy, Traefik, nginx) in front of the container. The app does not serve HTTPS
itself.

The proxy should pass the original `Host` header through. Caddy and Traefik do this by default;
with nginx, add `proxy_set_header Host $host;`. The app only accepts live-update connections
from pages served under its own host name, so other websites can't read your torrent list. If
your proxy can't pass `Host` through, list the address you open the app at instead:
`-e GRIMTORRENTER_ALLOWED_ORIGINS=https://torrents.example.com`. If you call the API from your
own scripts, plain `curl` works as before. Only requests a browser sends on behalf of another
website are refused.

## Using it with Sonarr, Radarr or Scryer

GrimTorrenter answers the part of qBittorrent's API that Sonarr, Radarr and Scryer use, so you add
it to them as a **qBittorrent** download client. They can then send it downloads, follow their
progress, and remove them once they've finished seeding.

### 1. Create an API key

In GrimTorrenter, open Settings → Security → **API keys**. Create one key for each app (name
them `sonarr`, `radarr`, and so on) and copy each as it's shown, because it's shown only once.
Revoking a key cuts off that app alone.

Keys are only checked while *Require a password* is on. While it's off, anyone who can reach
GrimTorrenter can use this API too, key or no key. Turn it on if the apps reach GrimTorrenter over
a network you don't fully trust.

### 2. Add the download client

In Sonarr or Radarr: Settings → Download Clients → **+** → **qBittorrent**.

| Field | Value |
|---|---|
| Host | The address the app reaches GrimTorrenter at. If both run in the same Docker Compose file, that's the service name, `grimtorrenter`. |
| Port | `8080`, GrimTorrenter's port inside the container. Use the host port instead (`8087` in the [What to change](#what-to-change) example) if the app reaches it through the host. |
| API Key | The key from step 1. |
| Username, Password | **Leave both empty.** If either is filled in, the app tries to log in instead of using the key. |
| Category | For example `tv` or `movies`. It's created as a label. If a label of that name already exists, type it with exactly the same capitals, or the Test fails. |
| Post-Import Category | Optional, works the same way. |
| Recent / Older Priority | Leave at *Last*. GrimTorrenter has no download queue, so *First* does nothing. |
| Initial State | *Started* or *Stopped* both work. *Force Started* is the same as *Started*. |

Press **Test**, then **Save**.

Scryer: add a **qBittorrent** download client with the same address, put the key in its API key
field, and leave its username and password empty.

### 3. Make sure both sides see the same files

Once a download finishes, the app imports it from the path GrimTorrenter reports, which is a path
inside GrimTorrenter's container: `/app/downloads/…`. The app has to be able to open that path
itself. Either:

- **mount the same downloads folder at `/app/downloads` in the app's container too** (simplest),
  for example `- ./data/downloads:/app/downloads` in both services; or
- in Sonarr or Radarr, add a **Remote Path Mapping** (Settings → Download Clients): Host as
  entered above, Remote Path `/app/downloads/`, Local Path where the app sees the same folder.

If imports fail with "path does not exist", this is the cause.

### How it behaves

- **Categories and tags are labels.** A torrent's first label is its category, and the app's tags
  are its other labels. You can see them and filter by them in the UI like any label. The apps
  find a category by its name, so renaming or deleting one in Settings → Labels makes them lose
  track of its downloads. So can removing a torrent's first label, which makes the next one
  its category.
- **Removing finished downloads.** With *Remove Completed* on, Sonarr and Radarr remove a
  torrent only once GrimTorrenter has stopped it at its seeding limit. The limit comes from the
  indexer if it sets one, otherwise from Settings → Seeding. With neither, nothing is ever
  removed. A torrent you pause yourself before its limit stays in their list.
- **Added files are always checked.** Options to skip the hash check, to download in order, or to
  choose a content layout are accepted and ignored.
- **Scryer:** a download folder chosen by Scryer's routing is ignored. Everything goes to the
  downloads folder, and imports still work. A release that Scryer can only offer as a web link to
  a `.torrent` file, rather than the file itself or a magnet, is refused for now, and shows in
  Scryer as refused by the client.
- **Behind a reverse proxy**, the API key setup above needs nothing more. If you log Scryer in with
  a username and password instead, and the proxy doesn't pass the `Host` header through, add
  Scryer's address for GrimTorrenter to `GRIMTORRENTER_ALLOWED_ORIGINS` (see
  [Exposing it to the internet](#exposing-it-to-the-internet)).

### Without an API key: Torrent Blackhole

The apps can also hand torrents over through the watch folder, with no connection at all. Switch
on Settings → Watch folder, then add a **Torrent Blackhole** download client: *Torrent Folder* is
the watch folder as the app sees it, and *Watch Folder* is the downloads folder as it sees it.
Turn on *Save Magnet Files* (extension `.magnet`) so magnets work too, and keep *Read Only* on so
the app copies files rather than moving them out from under a seeding torrent.

This is the fallback, not the recommendation. The app sees neither progress nor errors, never
removes anything, and decides a download is finished when its files stop changing, which a
stalled download can look like.

## Keyboard and screen readers

Every control is reachable with `Tab` and works with `Enter` or `Space`; there are no
single-key shortcuts. On a speed graph, focus the graph and use `←` / `→` (or `Home` / `End`)
to read one moment's figures, or open *Show as a table* for all of them.

## Known limitations

Please don't report these as bugs.

- **IPv4 only.** No IPv6 peers, and the blocklist takes IPv4 ranges only.
- **BitTorrent v1 only.** No v2 or hybrid torrents.
- **No automatic port forwarding.** There is no UPnP or NAT-PMP, so the BitTorrent port has to
  be forwarded on your router by hand. Until it is, the Engine page shows no incoming
  connections; downloads still work.
- **Behind a VPN, incoming connections usually don't work.** Peers would have to reach you
  through the VPN, and most VPNs don't forward ports, so the Engine page shows no incoming
  connections however your router is set up. Downloads still work over outgoing connections,
  with fewer peers and a slower start - provided the container can reach the internet at all;
  see [Running behind a VPN](#running-behind-a-vpn). A port forwarded by the VPN provider works
  only if it is a fixed number you can set as the BitTorrent port; a port the provider assigns
  and changes can't be picked up automatically.
- **Private trackers that whitelist clients will reject it.** It identifies itself honestly as
  GrimTorrenter, which no tracker knows yet.
- **You can't choose files or a location when adding**, and a torrent's data can't be moved
  afterwards. To pick files before anything downloads, add the torrent paused, set file
  priorities under *Files* on its page, then resume it. That works for `.torrent` files; a
  magnet link added paused has no file list until it has been resumed once.
- **Deleting a torrent's files from the downloads folder doesn't remove the torrent.** After a
  restart or a recheck it shows an error saying the files are missing, and downloads nothing.
  The Inbox raises it with two buttons: *Remove from the library* if you moved the files
  yourself, or *Check the files again* to download them again. A file deleted while its
  torrent is running isn't noticed until then.
- **With a SOCKS5 proxy, DHT, µTP, local discovery and incoming connections are switched off**
  by default, so nothing bypasses the proxy. Changing that needs a restart.
- **No HTTPS.** See above.

## Reporting a problem

Open an issue at <https://github.com/raistlen-grim/grim-torrenter/issues> with:

- the version shown at the bottom of every page (also on the Engine page);
- what you did, what you expected, and what happened;
- a screenshot of the Engine page if it's a setup or connection problem;
- the container log from around the time it happened:

  ```sh
  docker logs --since 30m grimtorrenter
  ```

  The log can contain tracker addresses and peer IP addresses. Read it through before posting.

## Upgrading

With Docker Compose:

```sh
docker compose pull
docker compose up -d
```

With plain Docker, fetch the new image, remove the old container and run the same `docker run`
command again. Your data is in the `data` folders, not in the container, so removing it loses
nothing.

```sh
docker pull ghcr.io/raistlen-grim/grim-torrenter:latest
docker stop grimtorrenter && docker rm grimtorrenter
```

If you named a version number rather than `latest`, change it to the new one first.

Your torrents and settings live in the config folder and are picked up again on start, and
downloaded data is re-verified. Between test builds this is not guaranteed: a new build may
not be able to read older state, in which case start again with an empty config folder.

## Development

Three parts: `grimtorrenter-engine` (plain Java, the protocol), `grimtorrenter-app` (Quarkus,
the REST API and WebSocket), and `frontend` (Angular). Requires JDK 25, Maven and Node 24.

```sh
mvn test                                  # all backend tests
mvn -pl grimtorrenter-app -am quarkus:dev # backend on :8080 with live reload
cd frontend && npm ci && npm start        # UI on :4200, proxying /api and /ws to :8080
```

In dev mode the BitTorrent port is 7881 rather than 6881.

To run a container built from your working tree instead of the published image, add the build
file (or set `COMPOSE_FILE` in `.env`, see `.env.example`):

```sh
docker compose -f docker-compose.yml -f docker-compose.build.yml up -d --build
```

Every pull request, and every push to `main`, runs the backend tests, the frontend tests and a
production build of the frontend (`.github/workflows/tests.yml`).

To publish a release, bump `<version>` in `pom.xml` and both module poms, commit, and push a
matching tag. The release workflow (`.github/workflows/release.yml`) checks the tag against the
poms, runs the backend and frontend tests, and pushes `:<version>` and `:latest` for amd64 and
arm64:

```sh
git tag v<version> && git push origin v<version>
```

To build and push from your own machine instead (one architecture, yours; needs a GitHub token
with the `write:packages` scope), `scripts/release.sh` runs the same version checks first:

```sh
docker login ghcr.io -u raistlen-grim
scripts/release.sh            # or --no-push to build only
```

Design decisions are recorded one per file in [`design_docs/`](design_docs/); `PROGRESS.md` is
the running status and `TODO.md` the backlog.

## Licence

Copyright (C) 2026 James Hayne.

GrimTorrenter is free software: you can redistribute it and/or modify it under the terms of the
GNU Affero General Public License, version 3, as published by the Free Software Foundation. It is
distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. The full text is in
[`LICENSE`](LICENSE).

In practice: you may use, modify and share it, and if you run a modified version for other people
to use over a network, you must make your modified source available to them. The *Source* link at
the bottom of the UI points at the code this build came from; if you run a modified version,
point it at yours (`SOURCE_URL` in `frontend/src/app/shell/shell.ts`).
