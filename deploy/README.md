# Running the Vancsplora server on a laptop at home

This guide is for Ubuntu 22.04 or newer and takes about an hour the first time. You need an account on the laptop that may use `sudo`.

How it fits together:

    phone or browser  ->  Cloudflare  ->  tunnel  ->  cloudflared on the laptop  ->  Vancsplora server

The laptop calls Cloudflare, never the other way round. **Do not open a port on your router and do not set up port forwarding.** If a guide asks for that, it is not for this setup.

In the commands below, replace:

- `laptop` with the laptop's name or address (with Tailscale, the name shown in the Tailscale app)
- `you` with your user name on the laptop
- `vancsplora.fyi` with your domain, if it is a different one

Lines marked **Mac** run on the computer with the project. Lines marked **Laptop** run on the laptop, after `ssh you@laptop`.

## 1. Prepare the laptop

**Laptop**

    sudo apt update && sudo apt upgrade
    sudo apt install openjdk-17-jre-headless curl unattended-upgrades
    sudo dpkg-reconfigure -plow unattended-upgrades

Answer "Yes" to the last question. Security updates then install themselves.

Check the memory. The "available" number should be at least 600 MB:

    free -m

### Keep it awake with the lid closed

    sudo mkdir -p /etc/systemd/logind.conf.d
    printf '[Login]\nHandleLidSwitch=ignore\nHandleLidSwitchExternalPower=ignore\nHandleLidSwitchDocked=ignore\n' | sudo tee /etc/systemd/logind.conf.d/lid.conf
    sudo systemctl mask sleep.target suspend.target hibernate.target hybrid-sleep.target
    sudo reboot

Then keep the laptop plugged in, on a hard surface with air around it, not in a drawer or under a blanket. Look at the battery now and then: an old battery that bulges is a fire risk and has to come out.

To undo this: `sudo rm /etc/systemd/logind.conf.d/lid.conf`, then `sudo systemctl unmask sleep.target suspend.target hibernate.target hybrid-sleep.target` and reboot.

## 2. Install the server

**Mac**, in the project folder

    ./gradlew :server:build :server:distTar
    scp server/build/distributions/server.tar deploy/vancsplora.service deploy/server.env.example deploy/cloudflared-config.yml you@laptop:

**Laptop**

Make a user that nobody can log in as, and the folders:

    sudo useradd --system --no-create-home --shell /usr/sbin/nologin vancsplora
    sudo mkdir -p /opt/vancsplora/releases /etc/vancsplora

Unpack the server into a folder named after today, and point `current` at it:

    RELEASE=/opt/vancsplora/releases/$(date +%Y-%m-%d-%H%M)
    sudo mkdir "$RELEASE"
    sudo tar -xf ~/server.tar -C "$RELEASE" --strip-components=1 --no-same-owner
    sudo chmod -R u=rwX,go=rX "$RELEASE"
    sudo ln -sfn "$RELEASE" /opt/vancsplora/current

Copy the settings. Only root can read them:

    sudo install -o root -g root -m 600 ~/server.env.example /etc/vancsplora/server.env
    sudo nano /etc/vancsplora/server.env

In `nano`, paste the Ticketmaster key and the TMDB key if you have them, then press Ctrl+O, Enter, Ctrl+X. Leave `GEOCODER_URL` empty unless you want address search off (`off`). Never put this file in the project folder or in a message.

Start it, now and after every restart:

    sudo install -o root -g root -m 644 ~/vancsplora.service /etc/systemd/system/vancsplora.service
    sudo systemctl daemon-reload
    sudo systemctl enable --now vancsplora

Wait a minute, then check:

    curl http://127.0.0.1:8080/v1/health

You should see `"ok":true` and a number of items for places, weather and surf. Places can take a few minutes. If it says `"ok":false`, the `problem` texts say why.

Make sure that only the laptop itself can reach the server:

    sudo ss -ltnp | grep 8080

The address has to start with `127.0.0.1` (it may be written `[::ffff:127.0.0.1]`). If you see `0.0.0.0` or `*`, stop the server and correct `HOST` in the settings.

## 3. Connect it to the internet

First buy the domain in Cloudflare, or move it there. Then, on the **Laptop**, install Cloudflare's tunnel program:

    sudo mkdir -p --mode=0755 /usr/share/keyrings
    curl -fsSL https://pkg.cloudflare.com/cloudflare-main.gpg | sudo tee /usr/share/keyrings/cloudflare-main.gpg >/dev/null
    echo 'deb [signed-by=/usr/share/keyrings/cloudflare-main.gpg] https://pkg.cloudflare.com/cloudflared any main' | sudo tee /etc/apt/sources.list.d/cloudflared.list
    sudo apt-get update && sudo apt-get install cloudflared

Log in. The command prints a link; open it in a browser on any computer and choose your domain:

    cloudflared tunnel login
    cloudflared tunnel create vancsplora

The second command prints an id such as `1a2b3c4d-...` and the place of a `.json` file. That file is a password for the tunnel. Copy both files to their place, with your id instead of `TUNNEL-ID`:

    sudo mkdir -p /etc/cloudflared
    sudo install -o root -g root -m 600 ~/.cloudflared/TUNNEL-ID.json /etc/cloudflared/TUNNEL-ID.json
    sudo install -o root -g root -m 644 ~/cloudflared-config.yml /etc/cloudflared/config.yml
    sudo nano /etc/cloudflared/config.yml

Write your id over `TUNNEL-ID` in both places. Then:

    cloudflared tunnel --config /etc/cloudflared/config.yml ingress validate
    cloudflared tunnel route dns vancsplora api.vancsplora.fyi
    sudo cloudflared --config /etc/cloudflared/config.yml service install
    sudo systemctl enable --now cloudflared

Check from your phone, with Wi-Fi off: `https://api.vancsplora.fyi/v1/health`

When it works, delete the two login files that are no longer needed on the laptop: `rm ~/.cloudflared/TUNNEL-ID.json ~/.cloudflared/cert.pem`. (With `cert.pem` someone could change your domain. If you need it again, run `cloudflared tunnel login`.)

In the Cloudflare dashboard, turn on:

- SSL/TLS, Edge Certificates: "Always Use HTTPS", and minimum TLS version 1.2
- Your own Cloudflare account: two-factor login

Leave "Remove visitor IP headers" off. The server uses that header to count requests per visitor, and never writes it down.

Last, set `API` and `SITE` in `shared/src/commonMain/kotlin/tech/hookin/vancsplora/AppConfig.kt` to your domain, add it to `connect-src` in `webApp/src/wasmJsMain/resources/index.html`, and build the apps again.

## 3b. Or connect it with Tailscale Funnel

This is how Vancsplora runs now: no domain and no Cloudflare account. Tailscale Funnel gives the laptop a public https
address, and passes requests under `https://datadino.tailcb612b.ts.net/vancsplora` on to the server on `127.0.0.1:8080`,
without the `/vancsplora` part. Other apps on the laptop keep their own paths on the same address. As with
Cloudflare, the laptop calls out and no port on the router is opened. Use this or step 3, not both.

The laptop has to be in your tailnet already (it is: `datadino`). Then:

1. In `/etc/vancsplora/server.env` (`sudo nano /etc/vancsplora/server.env`), keep `HOST=127.0.0.1` and set:

       ALLOWED_ORIGINS=https://annah00k.github.io
       CLIENT_IP_HEADER=X-Forwarded-For

   The first lets the website on GitHub Pages call the API. The second tells the server where Tailscale writes the
   visitor's address. Then `sudo systemctl restart vancsplora`.

2. **Laptop**

       sudo tailscale funnel --bg --set-path /vancsplora http://127.0.0.1:8080

   This adds one path and leaves the others alone. If Funnel was never used on this tailnet, it prints a link first:
   open it, allow Funnel, and run the command again. It stays on after restarts. `tailscale funnel status` shows what
   is public.

3. Check from your phone, with Wi-Fi off: `https://datadino.tailcb612b.ts.net/vancsplora/v1/health`

Only what `tailscale funnel status` lists is public. SSH and everything else on the laptop stay inside the tailnet. The name
`datadino.tailcb612b.ts.net` appears in public certificate logs, as every https name does.

To take Vancsplora off the internet at once: `sudo tailscale funnel --set-path /vancsplora off`. This leaves the
other paths on.

The app's addresses are in `shared/src/commonMain/kotlin/tech/hookin/vancsplora/AppConfig.kt` (`API`, `SITE`). The
website's page also lists the API in its Content-Security-Policy (`webApp/src/wasmJsMain/resources/index.html`).

## 4. Members

Members are the few people who join with an invitation. The website and everyone else keep using the app without an account.

### First, a short command

The commands below run the server's own program next to the running server, as the service user. **Laptop**, once:

    cat >> ~/.bashrc <<'END'
    vancsplora() { (cd / && sudo -u vancsplora env DATA_DIR=/var/lib/vancsplora JAVA_OPTS=-Xmx64m /opt/vancsplora/current/bin/server "$@"); }
    END
    source ~/.bashrc

### The owner

The owner invites people and decides about feature requests. There is one. **Laptop**

    vancsplora owner "Your Name"

This prints a code. Type it into the app on your phone within 7 days. It works once. The name can be changed in the app later.

### Accounts prepared for the family

`deploy/install.sh` does all of this together with an update of the server: put it, `server.tar`, `vancsplora.service` and `people.json` into one folder of your own on the laptop and run `sudo bash install.sh`. It goes back to the version before if the new one does not answer. By hand it goes like this.

Instead of inviting everyone one by one, write them down in a file, as in `people.example.json`: name, `Vancouverite` or `Alien`, the same word under `household` for those who live together, `owner` for one, and the home if you know it. **The file holds names and an address. Never put it into the project, which is public.** Copy it to the laptop, readable for the server only, and then: **Laptop**

    sudo install -o vancsplora -m 600 ~/people.json /var/lib/vancsplora/people.json
    vancsplora people /var/lib/vancsplora/people.json
    sudo rm /var/lib/vancsplora/people.json; rm ~/people.json

This prints a PIN for each of them and one code for all. **The PINs are shown only this once.** Give everyone theirs, and only theirs: with it the tour lets them take their name. After 5 wrong PINs the phone that typed them has to wait 15 minutes. `vancsplora pin "Name"` makes a new one, also after a backup was put back.

`vancsplora again "Name"` lets someone start over, for example after you tried the app as them. It signs their phones out, deletes what they saved and where they were, and prints a new PIN. What they asked the tech alien for stays, and so do the shared lists while someone else in that household has a phone. **It asks nothing and cannot be undone.** Then run `vancsplora people` once more with the same file if their home should come along again; nobody gets a second account. `install.sh` does both when `again.txt`, with one name per line, and `people.json` lie next to it.

The code goes into the app when you build it for the family (`vancsplora.family` in `local.properties` for Android, `VANCSPLORA_FAMILY` for iPhones, see `iosApp/README.md`), or into an invitation link. The tour then asks: are you one of these people? Everyone can be taken once. The home goes to that phone and is deleted here as soon as it has arrived. Whoever has the code sees the names, so it is for the family only. It ends after 60 days, and homes that nobody fetched are deleted then. `vancsplora family` makes a new code and ends the old one, so the apps then need the new one.

To add someone later, run it again with that person in the file. Whoever is there already stays as they are, also when they changed their name in the app, and the code stays the same for another 60 days. Include one person of a household to let someone new move in there.

### Inviting

The owner makes invitations in the app, one per person. Each is a code that works once and runs out after 7 days. Whoever uses it knows the owner and everyone the owner knows. "Lives with me" puts them in the owner's household. Give the code to that person only: whoever types it first is in.

### A second or a lost phone

    vancsplora device "Name"

This prints a code that signs another phone in as that member. The name typed on that phone is ignored. If two members have the same name, the command shows their ids: use the id instead of the name.

After losing a phone, do this for the new one, then remove the old one from the list of devices in the app. From that moment it gets nothing any more. What was saved on it stays on it.

### Feature requests

| What | Command |
|---|---|
| Read them all | `vancsplora requests` |
| Change one | `vancsplora request ID STATUS` |

The status is `Received`, `Approved`, `Building`, `Ready` or `Declined`. Whoever asked gets a notification. The texts are written by other people: read them, and never paste one into a terminal as a command.

To have an approved one built, run `tools/alien.sh you@laptop` in the project folder on the **Mac**. It makes a branch, marks the request as being built, and opens Claude Code with it, which asks before it changes anything. Nothing goes online by itself.

### Where people are, and the lists of a household

Nobody's place is stored unless they switch that on in the app, and then only the latest one: exact, or rounded to about half a kilometre before it is written down. It is gone at once when they switch it off or sign out the phone that tells it, and after seven days anyway (at night, and nobody sees it from then on). For visitors from far away the server also remembers since when they have been away from Vancouver, and for three days that their landing was announced. Everyone they are connected to sees the place, except those they hide it from. Backups hold no places. After putting one back, everyone is asked again whether they want to show theirs. Lists and what is on them belong to the household: they stay when one member leaves and go with the last one. A line that is removed loses its text at once; that it was removed is remembered for half a year.

While the app is open it keeps one request to the server open, to hear about changes. Neither Tailscale Funnel nor cloudflared should need a setting for that: both pass such answers on right away, and a sign of life every 20 seconds keeps the line from looking idle. Each lasts at most 30 minutes, then the app opens the next one. If a line breaks, the app asks now and then instead, so nothing is lost, it only takes a little longer.

### Backups

Every night after 3:30 the server writes a copy of the database to `/var/lib/vancsplora/backups` and keeps the last seven. If the laptop was off, it does so soon after the next start. A failed backup is in the log: `sudo journalctl -u vancsplora | grep -i backup`. The copies are on the same disk, so put one somewhere else now and then:

    sudo ls -l /var/lib/vancsplora/backups
    sudo install -o "$USER" -m 600 /var/lib/vancsplora/backups/vancsplora-DATE.db ~/

They hold names, plans and lists, so treat them like a diary. Someone who deletes their account is gone from the server at once, and from the backups after seven days. Delete copies elsewhere yourself.

To put one back:

    sudo systemctl stop vancsplora
    sudo mkdir -p /root/vancsplora-before
    sudo sh -c 'mv /var/lib/vancsplora/vancsplora.db* /root/vancsplora-before/'
    sudo install -o vancsplora -g vancsplora -m 600 /var/lib/vancsplora/backups/vancsplora-DATE.db /var/lib/vancsplora/vancsplora.db
    sudo systemctl start vancsplora

Move all of the `vancsplora.db*` files, as above: a leftover `-wal` file would spoil the copy. Phones notice and send what the copy does not have. Phones that joined after the copy was made need a new code, and accounts that were deleted since then are back: delete them again. When all is well: `sudo rm -r /root/vancsplora-before`

### Notifications

Without keys everything works, only no phone rings. You need one key per kind of phone:

- **iPhone**: a paid Apple Developer account. Under Certificates, Identifiers & Profiles, Keys, make a key with "Apple Push Notifications service". Download the `.p8` file (possible only once) and note the key id and your team id.
- **Android**: in the Firebase console, Project settings, Service accounts, "Generate new private key". This gives a `.json` file.

**These files are passwords. They never go into the project folder, a chat, an e-mail or a cloud folder.** Copy them straight to the laptop. **Mac**

    scp ~/Downloads/AuthKey_ABCDE12345.p8 you@laptop:apns.p8
    scp ~/Downloads/YOUR-PROJECT.json you@laptop:fcm.json

**Laptop**, only root may read them:

    sudo install -o root -g root -m 600 ~/apns.p8 /etc/vancsplora/apns.p8
    sudo install -o root -g root -m 600 ~/fcm.json /etc/vancsplora/fcm.json
    rm ~/apns.p8 ~/fcm.json

The server cannot open that folder. systemd hands it a copy in memory. Tell it so with `sudo systemctl edit vancsplora`, and write between the comment lines (leave out a line whose file you do not have, or the server will not start):

    [Service]
    LoadCredential=apns.p8:/etc/vancsplora/apns.p8
    LoadCredential=fcm.json:/etc/vancsplora/fcm.json

Then in `/etc/vancsplora/server.env`:

    APNS_KEY_FILE=/run/credentials/vancsplora.service/apns.p8
    APNS_KEY_ID=ABCDE12345
    APNS_TEAM_ID=your team id
    APNS_TOPIC=the app's bundle id
    APNS_SANDBOX=false
    FCM_SERVICE_ACCOUNT_FILE=/run/credentials/vancsplora.service/fcm.json

`APNS_SANDBOX=true` is for an app that was started from Xcode, `false` for TestFlight and the App Store. One server serves only one of the two. Then:

    sudo systemctl restart vancsplora
    sudo journalctl -u vancsplora -n 20

The log says `push to Ios and Android`. The keys are read at the start only, so restart after changing one. If a key was seen by someone else, revoke it at Apple or Google and make a new one. Delete the downloads on the Mac too.

## Everyday commands

**Laptop**

| What | Command |
|---|---|
| Is it running? | `systemctl status vancsplora` |
| What does it say? | `sudo journalctl -u vancsplora -n 50` |
| Watch it live (Ctrl+C to leave) | `sudo journalctl -u vancsplora -f` |
| Are all feeds fresh? | `curl http://127.0.0.1:8080/v1/health` |
| Restart | `sudo systemctl restart vancsplora` |
| Stop the server | `sudo systemctl stop vancsplora` |
| Cut off the internet at once | `sudo systemctl stop cloudflared`, or with Funnel `sudo tailscale funnel --set-path /vancsplora off` |
| Logs of the tunnel | `sudo journalctl -u cloudflared -n 50` |

The log has no addresses of visitors in it, and no searched home addresses: the log pattern also removes the query part of any web address, in case a library writes one. Tokens, invitation codes, where members are and what they save are not in it either. Keep `%safeMsg` and `%safeEx` if you ever change `logback.xml`. To keep logs small: `sudo journalctl --vacuum-size=200M`.

## Update

**Mac**

    ./gradlew :server:build :server:distTar
    scp server/build/distributions/server.tar you@laptop:

**Laptop**

    RELEASE=/opt/vancsplora/releases/$(date +%Y-%m-%d-%H%M)
    sudo mkdir "$RELEASE"
    sudo tar -xf ~/server.tar -C "$RELEASE" --strip-components=1 --no-same-owner
    sudo chmod -R u=rwX,go=rX "$RELEASE"
    sudo ln -sfn "$RELEASE" /opt/vancsplora/current
    sudo systemctl restart vancsplora
    sleep 15; curl http://127.0.0.1:8080/v1/health

The saved data stays, so places are there right after the restart. The database is brought up to date by itself. Update the server before the app: an older server leaves out saved things it does not know yet.

If `deploy/vancsplora.service` changed, copy it again as in step 2 and run `sudo systemctl daemon-reload` before the restart.

## Roll back

**Laptop**

    ls /opt/vancsplora/releases
    sudo ln -sfn /opt/vancsplora/releases/NAME-OF-THE-OLDER-ONE /opt/vancsplora/current
    sudo systemctl restart vancsplora

If the older server says that the database is newer than it knows, go forward again, or put back a backup from before the update (step 4). Delete releases you no longer need with `sudo rm -r /opt/vancsplora/releases/NAME`. Keep the last two.

## Uninstall

This also deletes all members, everything they saved, and the backups.

**Laptop**

    sudo systemctl disable --now vancsplora
    sudo cloudflared service uninstall
    sudo rm /etc/systemd/system/vancsplora.service
    sudo systemctl daemon-reload
    sudo rm -r /opt/vancsplora /etc/vancsplora /var/lib/vancsplora /etc/cloudflared
    sudo userdel vancsplora

Then delete the tunnel (Zero Trust, Networks) and the `api` DNS record in the Cloudflare dashboard.

## If something is wrong

- **`"problem":"The source could not be reached"` for every feed.** The laptop is offline, or it asks your router or Tailscale directly for names. The service may not reach the home network, on purpose. Run `cat /etc/resolv.conf`: it should say `nameserver 127.0.0.53`. If it does not, run `sudo ln -sf /run/systemd/resolve/stub-resolv.conf /etc/resolv.conf` and restart the server.
- **Only places has a problem.** The free map server is sometimes down for hours. The server tries again by itself and shows the last good copy meanwhile.
- **It stops again and again.** Look at the log. After five failed starts it waits for you: `sudo systemctl reset-failed vancsplora`, then start it.
- **Not enough memory.** If `free -m` shows little left, remove the desktop: `sudo systemctl set-default multi-user.target` and reboot. The laptop then starts with a plain text screen.
- **`The database cannot be opened`.** Usually a command was run as another user, so files in `/var/lib/vancsplora` belong to the wrong one. `sudo chown -R vancsplora:vancsplora /var/lib/vancsplora`, then start it again.
- **You use another port.** Change it in `server.env`, in `SocketBindAllow` in the service file, and in the tunnel's `config.yml`.

## Rules of the data sources

- **OpenStreetMap** (places): show "© OpenStreetMap contributors" with a link to https://www.openstreetmap.org/copyright. The data comes through https://overpass.private.coffee, once a day. They ask that your privacy policy mentions theirs.
- **Open-Meteo** (weather, surf): free only while the app has no adverts and no subscriptions. Show the `source` text next to the data, with a link to https://open-meteo.com.
- **BC Address Geocoder** (address search, https://www2.gov.bc.ca/gov/content/data/geographic-data-services/location-services/geocoder), run by the Province of British Columbia: show its source next to the results ("Address search: Province of British Columbia"). Used without a key; heavier use needs a free key from the province. The server asks at most once a second for everyone together, keeps answers in memory for a day and never on disk, and each visitor may search 10 times in 10 minutes. The app searches only when someone presses Save. To switch it off at once, set `GEOCODER_URL=off` and restart; the app needs no update. The privacy policy must say that typed addresses go through our server to the province, whose privacy statement applies.
- **Ticketmaster** (events): no income from it, always link to the event's page, and remove an event within 24 hours when its owner asks (`HIDDEN_EVENTS` in the settings). The app needs a privacy policy.
- **TMDB** (movies and series, https://www.themoviedb.org/api-terms-of-use): free only while the app earns nothing. Show their logo unchanged, less prominent than our own, with the sentence "This product uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB." Where to watch something comes from JustWatch, which must be named too, or they take the key away. Nothing may be kept longer than six months; the server keeps answers in memory for a day. Not for use with artificial intelligence. They allow about 40 requests a second, and the server has at most 8 on the way at once. To switch the search off, empty `TMDB_API_KEY` and restart; the app then shows its own guide and a link to JustWatch.

## Docker instead

Only if you already use Docker. Follow step 1, then in the project folder run `./gradlew :server:installDist`, copy `server.env.example` to `deploy/server.env` (`chmod 600`), and in `deploy` run `docker compose up -d --build`. The commands for members are then `docker compose exec server sh /app/bin/server owner "Your Name"` and so on. Use this or the systemd service, not both. Docker does not keep the server away from your home network the way the service does, so the service is the safer choice.
