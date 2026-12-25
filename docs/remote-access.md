# Reaching your server while away

PocketDev connects directly to your server over SSH. At home, the phone and the server usually share a network. Away from
home, the server often sits behind a router or firewall and cannot be reached.

SSH already encrypts the connection, so you do not need a VPN for confidentiality. You need one, or another route, only to
reach the server.

## Use a VPN

Install one of these on both the phone and the server, or on your router:

- **WireGuard:** you run it yourself, and one side must be reachable from the internet. See
  [installation](https://www.wireguard.com/install/) and [quick start](https://www.wireguard.com/quickstart/).
- **Tailscale:** builds on WireGuard and usually needs no router changes, but uses an account and a coordination service.
  See its [quick start](https://tailscale.com/docs/how-to/quickstart).

Android allows only one active VPN per user profile. Turning on a second one disconnects the first. PocketDev therefore
has no VPN of its own.

## Enter the address in PocketDev

1. Turn on the VPN on the phone.
2. In PocketDev, open **Settings → Servers**, edit the server and enter the server's address **inside the VPN** as the host, not its
   address in your home network. For Tailscale, that is the address or name shown in its app.
3. Leave the port unchanged unless the SSH server uses a different one there.
4. Tap **Save and test**.

If the VPN also routes your home network, the usual address keeps working and nothing has to change.

After an address change, PocketDev asks for the password again and shows the host fingerprint for confirmation. It is
still the same server, so the fingerprint must match one of its host keys. Compare it with the output on the server:

```bash
for key in /etc/ssh/ssh_host_*_key.pub; do ssh-keygen -lf "$key"; done
```

Do not trust the server if none of the lines match.

## If the server cannot be reached

When a connection fails and no VPN is active, PocketDev asks whether your VPN is turned on and offers a button to
Android's VPN settings. It is only a hint: the server may also be switched off or the address may be wrong.

## Do not expose password login

Avoid forwarding the SSH port to the internet while password login is allowed; such servers are attacked constantly. If
you must expose it, allow only key-based login (`PasswordAuthentication no` in `sshd_config`) and keep the server updated.
Test the key login before you turn passwords off.
