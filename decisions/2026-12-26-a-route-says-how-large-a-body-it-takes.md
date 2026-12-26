# A route says how large a body it takes

> From 2026-12-26: `:max-body-bytes` was one number for the whole server, enforced by Jetty's `SizeLimitHandler` before any route was found. An app with one route that takes a file (an upload, a copy of a chat moving between servers) had two choices, both wrong: raise the number for every route, the named messages included, whose handler reads its whole body into memory; or refuse the file.

**Decision:** the limit is the request's, not the server's. Every request's body is read through a counting stream that takes the settings' `:max-body-bytes` and no more (`groundwork-bridge.body`); Jetty's `SizeLimitHandler` is gone. A handler whose route takes more says how much, for that request: `(bridge/limit-request-body request max-body-bytes)` gives the request with its body readable up to that. Reading past the limit throws Jetty's own 413, which Jetty answers as before; a request whose Content-Length is already over the limit is refused at the first read, before a byte is taken.

**Why:** how much a route will read is that route's fact, as its rate limit is. With one number, the safe value for the many routes and the needed value for the one could not both hold. The default stays closed: a handler that says nothing gets the setting.

**Instead of:** a setting that maps paths to limits (the route's fact kept far from the route, in a second notation for paths); a limit handler per path in Jetty (the routes are reitit's, and Jetty would match them again its own way); raising `:max-body-bytes` and trusting every handler to stop reading (the named messages' own handler does not).

Changed for an app that says nothing: a request over the limit whose handler never reads its body is no longer refused, since nothing of it was read; one whose handler reads is refused as before, 413. Not changed: the setting, its meaning for every route that names no limit of its own, the 413.
