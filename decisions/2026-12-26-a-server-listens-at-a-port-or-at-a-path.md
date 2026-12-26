# A server listens at a port, or at a path

> From 2026-12-26: an app that serves only another program on its own machine (a front that has already checked who asks, and names them in a header) had only a port to listen on. A port on the machine is open to every user of the machine, so each of them could name anyone in that header.

**Decision:** the settings say where the server listens as one of two: `:ip` and `:port`, or `:unix-socket`, a path. At a path, who may connect is the file's to say: its folder's owner, group and mode. A started server says which it is: `{:port …}` or `{:unix-socket …}`. A socket an earlier run left at the path is replaced; a file or a folder there stays and the server does not start (`:groundwork-bridge/unix-socket-path-taken`); a stopped server removes its own.

A server that cannot start (its port is taken) now stops what it had begun before it throws: Jetty's own threads used to stay alive, and a program that caught the failure never ended.

**Why:** who may reach a server is then a fact of the machine anyone can read with `ls -l`, and it holds before the first byte is read. Nothing in the app has to keep a secret for it.

**Instead of:** a port on 127.0.0.1 and a key in a header (a secret to make, hand to both sides and rotate, checked only after the request is read); a port and a firewall rule naming the users who may connect (it works, but the rule lives apart from the server and says nothing when it is missing).

Not changed: settings that name `:ip` and `:port` mean what they meant; the PROXY protocol, the limits and the threads are the same on both.
