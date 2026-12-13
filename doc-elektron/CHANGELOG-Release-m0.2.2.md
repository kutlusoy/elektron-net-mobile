# Elektron Net: `elektron-net-mobile` Release m0.2.2

- **Version:** m0.2.2
- **Date:** December 11, 2026
- **Audience:** Testers, maintainers and users who want to know what a release added
- **Reference implementation:** [`elektron-net-mobile`](https://github.com/kutlusoy/elektron-net-mobile) `app/`, release names look like `v<node version>-m0.2.2` (see `guideline-distribution-and-signing.md` section 8.1)
- **See also:** [`CHANGELOG-Release-m0.2.1.md`](./CHANGELOG-Release-m0.2.1.md)
- **Website:** https://elektron-net.org | **X:** @elektronnet, @kutlusoy | **Telegram:** @elektronnet

This file lists the features this release added. Corrections are not listed.

---

**Status:** in preparation, branch `m0.2.2`. It continues from `m0.2.1`, the wallet version is 0.2.2.

## Units of a test network

- On Testnet4 every unit carries a t in front: tELEK, tmELEK, tbit and tlep, in balances, history, Send, Receive, the unit choice and notifications, so test coins are not mistaken for real ones. The explanations next to the unit choice (the names, the conversion table and the hint) use the same prefix. Mainnet keeps ELEK, mELEK, bit and lep.

## Peers by address

- Peers can be added by host name or IPv4 address (with an optional port) next to the onion and I2P addresses. Settings has a new card "Peers by address" with the list, an entry field and a remove button for each entry.
- Testnet4 starts with `testnet4.phtn.space` in the list. The list belongs to the user: once an entry is removed or added, the list is kept as saved.

## Test networks without blocks

- A test network that has no blocks yet, or none for days, counts as synchronized as soon as the node has peers and all headers, although the node still reports the initial block download. Wallets can be created, restored and used on an empty Testnet4.

## Pre-releases are easy to tell apart

- The launcher icon of a pre-release (package ending in `.nightly`) is amber, so it is not mistaken for the release app next to it. Pre-releases have their own package name and data, a release is never replaced by one.

## Release file names

- The APK of the testnet app is named `Elektron-Mobile-<version>-testnet4.apk` (before `…-testnet.apk`), so the file says which test network it runs. The release notes say Testnet4 as well.

## Mining rewards that are not mature yet

- Whoever mines to one address saw all rewards as available, because the node counts an immature reward on an address that was used before as "used". The wallet now moves those rewards to "Pending" until they have 100 confirmations, so the balance shows only coins that can be spent.



## Prepare a payment without a network

- While the node runs without a network (no connection, paused or switched to offline), Send is no longer blocked. The payment is created as a payment file (PSBT) and signed with the wallet if wanted, because it cannot be sent yet. The result screen shows the file as text and as a QR code (also animated), with Copy and Share, and lists recipient, amount, fee and total of the prepared payment next to it. The file can be saved, and sent later from the PSBT tool when the node has a network, or from another device.
- The screen says that the coins shown are the state of the last synchronization and may have been spent elsewhere since. Fee suggestions fall back to the lowest fee the node accepts when no estimate is available, and a custom fee rate stays possible under "Advanced payment".
- A wallet that received many small payments on one reused address (for example mining rewards) no longer fails to prepare a payment: only the fewest coins of such an address that cover the amount are used, at most 100, otherwise normal coin selection applies. If a payment still fails for a reason the app has no words for, the reason the node gave is shown under the message.
- The option to only create a PSBT (signed with the wallet key or unsigned, for handing to another person or device) now appears on the first Send screen as soon as "Advanced payment" is switched on, instead of on the review screen.
- The PSBT tool shows the reason the node gave under a failure the app has no words for, for example when broadcasting a payment file is refused.
- A payment that was sent while the node had no peers is announced again to the network as soon as the node is synchronized and has peers, and then every ten minutes while it is still unconfirmed. Before, it stayed in the local mempool of the node and never reached other nodes.
