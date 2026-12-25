# GitHub and self-hosted Forgejo

GitHub is the initial default. In **More → Git hosting**, enter the shared Forgejo base URL
(e.g. `https://forge.example.org:3443/git`) and Git SSH port. Save, then reopen
the page to choose Forgejo as the default. An optional access token with the
`read:user` permission lets PocketDev check the sign-in. It is stored encrypted,
sent only to that instance and removed when the base URL changes. **Projects** lets you override it for
each import or edit. Existing projects keep their provider. Removing Forgejo
disables its links and clones until you configure it again. Changing the shared
URL changes all Forgejo links. Editing a project never changes an existing Git
remote. Check that the selected directory points to the intended repository.

- **Phone.** For private HTTPS, compare the public certificate’s SHA-256
  fingerprint with the administrator over a separate trusted channel, then
  paste the verified leaf or private CA in PEM format. Never paste a private key.
  PocketDev checks TLS on save and before handing a link to the browser. After
  rotation verify a replacement independently. HTTP requires explicit consent
  and exposes authentication and draft content to network observers.
- **Browser.** Use a browser that trusts the instance independently. Install
  the verified CA there if needed. Do not bypass warnings. Review the destination
  and redacted draft before opening it. The URL can appear in history and logs.
  Submit only in the browser.
- **Development server.** Clones use SSH on the Forgejo hostname. Verify the
  fingerprint with the administrator before adding the host to known_hosts
  (for example via `ssh -T -p 2222 git@forge.example.org`). For existing HTTPS
  checkouts configure Git separately on that server, for example
  `git config --global http.https://forge.example.org:3443/git/.sslCAInfo /path/to/verified-ca.pem`.
  Keep certificate verification enabled. The phone never changes Git's trust store.

Quick import accepts an owner/name or the corresponding web URL. It checks
`~/Projects/name` and refuses a different origin. Use Advanced for a separate
path if two repositories share a name.
