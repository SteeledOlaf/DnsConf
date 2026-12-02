🌐 Languages: [󠁧󠁢󠁥󠁮󠁧󠁿**English**](README.md) | [**Русский**](README.ru.md)

[![Last Build](../../actions/workflows/github_action.yml/badge.svg?branch=main)](../../actions/workflows/github_action.yml)<br>

# DNS Block&Redirect Configurer

**Allows to set Redirect and Block rules to your Cloudflare and NextDNS accounts.**

**Ready-to-run via GitHub Actions.** [Video guide](https://www.youtube.com/watch?v=vbAXM_xAL5I)

## Comparison of Free Plans: NextDNS vs Cloudflare

|                         | NextDNS                                                         | Cloudflare                                                                                                           |
|-------------------------|-----------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------|
| **DNS Query Limit**     | 300,000 per month                                               | 100,000 per day                                                                                                      |
| **IPv4 Restrictions**   | DNS queries are limited to a single IP address (can be changed) | DNS queries are strictly limited to a single IP address (automatically assigned by Cloudflare and cannot be changed) |
| **DoH / DoT / IPv6**    | Unlimited                                                       | Unlimited                                                                                                            |
| **Setup API Limits**    | 60 requests per minute                                          | Unlimited                                                                                                            |
| **General Limitations** | None                                                            | Infrastructure is blocked by Roskomnadzor (availability issues in Russia)                                            |
| **Advantages**          | Built-in ad and tracker blocking options                        | More reliable and fast infrastructure                                                                                |

In summary: if you are located in Russia, **NextDNS** is your only viable option due to Roskomnadzor restrictions.

If you are in another country, **Cloudflare** offers more generous limits on the free plan. Tracker and ad blocking can also
be enabled by providing a domain blocklist in `BLOCK`, for example: https://small.oisd.nl/domainswild2

## Easy Setup

Use the configurator https://dns-conf-ui.vercel.app in **Quick** mode. It will automatically configure your DNS profile
and perform all required GitHub setup steps.

You only need to sign in with GitHub and provide **CLIENT_ID** and **AUTH_SECRET**. More details on where to find these
values here: [Setup credentials](#setup-credentials)

## Standard Setup

[Set up credentials](#set-up-credentials)

[Set up profile](#set-up-profile)

[Set up data sources](#set-up-data-sources)

[Set up exclude redirects (optional)](#set-up-exclude-redirects-optional)

[Set up a DNS donor](#set-up-a-dns-donor)

[Multiple profiles setup](#multiple-profiles-setup)

[GitHub Actions setup](#github-actions-setup)

---
## Set up credentials

### NextDNS credentials setup

1) Generate an **API KEY** from https://my.nextdns.io/account and set it as an **environment variable** `AUTH_SECRET`

2) Click on **NextDNS** logo. On the opened page, copy ID from Endpoints section.
   Set it as **environment variable** `CLIENT_ID`


### Cloudflare credentials setup

1) After signing up into a **Cloudflare**, navigate to _Zero Trust_ tab and create an account.

- Free Plan has decent limits, so just choose it.
- Skip providing payment method step by choosing _Cancel and exit_ (top right corner)
- Go back to _Zero Trust_ tab

2) Create a **Cloudflare API token**, from https://dash.cloudflare.com/profile/api-tokens

with 2 permissions:

    Account.Zero Trust : Edit

    Account.Account Firewall Access Rules : Edit

Set API token to **environment variable** `AUTH_SECRET`

3) Get your **Account ID** from : https://dash.cloudflare.com/?to=/:account/workers

Set **Account ID** to **environment variable** `CLIENT_ID`

---

## Set up profile

Set **environment variable** `DNS` with DNS provider name (**Cloudflare** or **NextDNS**)

---

## Set up data sources

Each data source must be a link to a hosts file,
e.g. https://raw.githubusercontent.com/Internet-Helper/GeoHideDNS/refs/heads/main/hosts/hosts

You can provide multiple sources split by coma:
https://first.com/hosts,https://second.com/hosts

### 1) Set up Redirects

Set sources to **environment variable** `REDIRECT`

Script will parse sources, filtering out redirects to `0.0.0.0` and `127.0.0.1`

Thus, parsing lines:

    0.0.0.0 domain.to.block
    1.2.3.4 domain.to.redirect
    127.0.0.1 another.to.block

will keep only `1.2.3.4 domain.to.redirect` for the further redirect processing.

+ Redirect priority follows sources order. If domain appears more than one time, the first only IP will be applied.

### 2) Set up Blocklist

Set sources to **environment variable** `BLOCK`

Script will parse sources, keeping only redirects to `0.0.0.0`, `127.0.0.1`, `::1`, and also lines containing domain only.

Thus, parsing lines

    1.2.3.4 domain.to.redirect
    0.0.0.0 domain.to.block
    127.0.0.1 another.to.block
    ::1 ipv6.to.block
    no-ip.just.domain

will keep only 

    domain.to.block
    another.to.block
    no-ip.just.domain
    ipv6.to.block
for the further block processing.

+ You may want to provide the same source for both `BLOCK` and `REDIRECT` for **Cloudflare**.
+ For **NextDNS**, the best option might be to set `REDIRECT` only, and then manually choose any blocklists at the
  _Privacy_ tab.

---

## Set up exclude redirects (optional)

Put domains to **environment variable** `EXCLUDE_REDIRECT` separated by coma, e.g. `instagram.com,twitch.com`

These domains and their subdomains:

- will be removed from existing redirect rules;
- won't be added with new ones.

---

## Set up a DNS donor

If IP addresses of domains are outdated, they can be updated via "donor" DNS. You need:
1) Create **environment variable** `DONOR_DNS`
2) Provide the **DNS-provider** that will be used as a **donor**.
   Use one of the following formats:
- **IPv4** (e.g. `111.88.96.50`)
- **DoH** (e.g. `https://xbox-dns.ru/dns-query`)

For instance, if your hosts-file supplies following:

    1.2.3.4 domain-1.to.redirect
    1.2.3.4 domain-2.to.redirect
    1.2.3.4 domain-3.to.redirect

Then, a `DONOR_DNS` value will be called for each domain, fetching new IP addresses:

    5.6.7.8 domain-1.to.redirect
    2.3.4.5 domain-2.to.redirect
    9.8.7.6 domain-3.to.redirect

Thus, the new IPs will be used for the further redirect rules upload process.

---

## Multiple profiles setup

### Restrictions

All profiles get _similar_ settings. That means `BLOCK`, `REDIRECT` and `EXCLUDE_REDIRECT` are **shared**.

### Multiple profiles of single provider

Put your profiles separated by coma **without whitespace** into related **environment variables**.
E.g., two NextDNS profiles must be set as shown:

- `AUTH_SECRET` has: `secret_NextDns_1,secret_NextDns_2`
- `CLIENT_ID` has `client_id_NextDns_1,client_id_NextDns_2`

### Multiple profiles of different providers

In addition to setting above, list provider for each profile in **environment variable** `DNS`. For example:

- `DNS` has: `NEXTDNS,CLOUDFLARE,NEXTDNS`
- `AUTH_SECRET` has: `secret_NextDns_1,secret_Cloudflare_1,secret_NextDns_2`
- `CLIENT_ID` has `client_id_NextDns_1,client_id_Cloudflare_1,client_id_NextDns_2`

---

## Script Behavior

### Cloudflare

Previously generated data will be removed. Script recognizes old data by marks:

+ Name prefix for List: **_Blocked websites by script_** and **_Override websites by script_**
+ Name prefix for Rule: **_Rules set by script_**
+ Different **_Session id_**. **_Session id_** is stored in a description field.

After removing old data, new lists and rules will be generated and applied.

If you want to clear **Cloudflare** block/redirect settings, set `ALLOW_CLEAR=true` and launch the script without
providing sources in the related **environment variables**. For example, an empty `BLOCK` value with
`ALLOW_CLEAR=true` removes the generated blocking data. Without `ALLOW_CLEAR=true`, the script stops before deleting
the existing configuration.

### NextDNS

For `REDIRECT`:

+ Existing domain will be updated if redirect IP has changed
+ If new domains are provided, they will be added
+ The rest redirect settings are kept untouched

For `BLOCK`:

+ If new domains are provided, they will be added
+ The rest block settings are kept untouched

Previously generated data is removed **ONLY** when both `BLOCK` and `REDIRECT` sources were not provided and
`ALLOW_CLEAR=true` was explicitly configured.

---

## GitHub Actions setup

#### Step-by-step video guide: [REDIRECT for NextDNS](https://www.youtube.com/watch?v=vbAXM_xAL5I)

#### Steps

1) Fork repository
2) Go _Settings_ => _Environments_
3) Create _New environment_ with name `DNS`
4) Provide `AUTH_SECRET` and `CLIENT_ID` to **Environment secrets**
5) Provide `DNS`,`REDIRECT`, `BLOCK`, `EXCLUDE_REDIRECT`, `DONOR_DNS`, and optional `ALLOW_CLEAR`, `DRY_RUN`,
   `CLOUDFLARE_GOOGLE_AI_ONLY`, and `DNSCONF_OWNER_ID` to
   **Environment variables**. Keep `ALLOW_CLEAR` unset or `false` during normal operation.

- The scheduled workflow runs every six hours. A manual run can use `apply_dns` to apply changes or `dry_run` to
  fetch and validate inputs and print the reconciliation plan without changing a provider.

### Reliability and security

- Cloudflare uses generation replacement: new block lists and disabled rules are created before the previous generation
  is removed. Failed creation is rolled back. Redirect domains are embedded directly into Gateway rules instead of
  consuming one Gateway List per destination IP. Inline redirects are split at Cloudflare's 100-values-per-policy limit.
  Keep enough block-list/rule quota for two generations to coexist briefly.
- Redirect entries under a `# Google AI` heading are refreshed first by reusing existing managed rule slots. If the
  500-policy Cloudflare quota cannot hold two full generations, Google AI is still updated and the rest of the previous
  generation is preserved. These priority entries override `EXCLUDE_REDIRECT` and may reuse lower-priority managed
  slots when necessary.
- Google AI routes (`# Google AI` or `# Google Gemini AI`) retain all source IP candidates until selection.
  In hosts mode, one common source IP is selected for the whole Google AI domain set. If there is no common candidate, the plan
  fails before changing Cloudflare instead of silently using different exits for related API calls.
  Each common endpoint is checked using HTTPS with SNI and certificate/hostname validation. For Gemini the probe
  requests `/app`, rejects HTTP 429, `/sorry/` redirects, explicit unusual-traffic pages and server errors.
  A successful TLS handshake alone is not a health check. These anonymous probes cannot validate a signed-in session.
- Optional `CLOUDFLARE_GOOGLE_AI_PREFERRED_IPS` is a comma-separated preference order for addresses tested on your
  connection. Preferences only apply to IPs present for that domain in the current source. Runner-verified preferences
  are tried first, followed by other runner-verified common candidates. If none are reachable from the runner, an explicit
  local preference may still be used for a network timeout; it NEVER overrides a received Google challenge or HTTP error.
  All results are logged.
  Missing preferred IPs fall back to runner-verified source candidates. A stale preference cannot
  be diagnosed from the runner alone; recheck it locally when connectivity changes. Keep `DONOR_DNS=-` to use
  GeoHideDNS IPs unchanged. DNS clients continue to validate TLS certificates normally.
  GeoHideDNS also publishes an EU source at `https://raw.githubusercontent.com/Internet-Helper/GeoHideDNS/refs/heads/main/hosts/eu/hosts`;
  it can be appended to `REDIRECT` to provide additional IP candidates when the RU servers are unreachable.
  The corresponding official US source is `https://raw.githubusercontent.com/Internet-Helper/GeoHideDNS/refs/heads/main/hosts/us/hosts`.
- To try a different Google AI IP source, choose `google_ai_ip_source` in **Actions → Run workflow** and enable
  `dry_run` to test it. Choose `hosts` for the IPs in `REDIRECT` or select a DoH preset from
  [DnsConfUI's donor catalog](https://github.com/noVibe/DnsConfUI/blob/8dc892109fa88aaa065cbddb52bd726a75c77b02/src/domain/dns-donors.ts).
  Xbox DNS is also available as `xbox-dns`.
  The `configured` choice and scheduled runs use the `CLOUDFLARE_GOOGLE_AI_IP_SOURCE` Actions variable from
  the `DNS` environment or repository. It accepts a preset name, `hosts`, or a public HTTPS DoH URL.
  An empty variable keeps the existing `REDIRECT` and `DONOR_DNS` behavior.
  An explicit DoH source must provide a common public IPv4 for `gemini.google.com`,
  `geminiweb-pa.clients6.google.com`, and `geminiweb-pa.clients.google.com` and pass the Gemini HTTPS probe.
  Other Google AI domains from `REDIRECT` retain their existing managed inline overrides. Dry runs read these
  Cloudflare rules without writing changes. Hosts-file IP preferences do not apply to this DoH mode.
- In Google-AI-only mode, identical enabled rules are retained without rewriting or recreating them on every schedule.
  If the selected source or HTTPS probe finds no usable common address, the run warns and retains existing rules when an active managed
  Gemini override already exists. The first setup fails if there is no active override to keep.
- For NextDNS, optional `COMPRESS=true` collapses covered subdomains when preparing desired rewrites.
  It does not purge existing rewrites.
- `python scripts/probe_google_ai_dns.py https://us.geohide.ru/dns-query --check-gemini` probes the provider's DoH
  answers and classifies the anonymous `/app` response. It sends no browser cookies and never solves CAPTCHA.
  GeoHideDNS only proxies its listed hostnames: DNS overrides cannot force its server to proxy Google sign-in,
  `www.google.com/sorry` or reCAPTCHA hosts that the provider does not support. Persistent challenges require provider support.
- `CLOUDFLARE_GOOGLE_AI_ONLY=true` keeps only redirects from the supported Google AI sections and removes all other
  DnsConf-managed Cloudflare rules and lists after the Google AI generation is active. Unmatched requests use
  Cloudflare's default resolver. Keep devices configured with the location-specific
  `https://<subdomain>.cloudflare-gateway.com/dns-query` endpoint so the entire device-to-Cloudflare path uses DoH.
- `DNSCONF_OWNER_ID` is a stable ownership namespace. It defaults to `default`; avoid changing it after first use.
- List sources and DoH donors must be public HTTPS endpoints. Loopback, private, link-local, and multicast targets are
  rejected.
- Use a dedicated Cloudflare API token scoped to the required account and the minimum Zero Trust/Gateway edit
  permissions.
- Authentication and provider API errors produce a failing process exit code, so a green workflow means all requested
  operations were acknowledged.

+ The action is executed every 6 hours at minute 17 (`17 */6 * * *`, UTC). To set another interval, change cron in
  `.github/workflows/github_action.yml`.
+ You can run the action manually via `Run workflow`: leave `apply_dns` disabled for a build-only validation, or enable
  it to apply the configuration to the DNS providers.
