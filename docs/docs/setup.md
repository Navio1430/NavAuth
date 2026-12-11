# Setup

Detailed setup tutorial is still under construction.
Follow [Requirements page](/requirements) for requirements details.
If you have basic knowledge of how **Velocity** proxy works, then it shouldn't
be a problem for you to figure it out how to make things work.

## Download

Every release is on the [GitHub releases page](https://github.com/Navio1430/NavAuth/releases)
and on Modrinth. A GitHub release holds the two NavAuth jars, the
[AjQueue integration](/integrations/ajqueue) jar and `SHA256SUMS.txt`:

- `navauth-velocity-X.Y.Z.jar`, the **full** jar: every library inside, needs no internet. Take
  this one when unsure.
- `navauth-velocity-X.Y.Z-lite.jar`, the **lite** jar: about 2 MB, downloads its libraries on the
  first start. See [Full and lite jar](/general/full-and-lite-jar).

Put exactly one NavAuth jar into `plugins/`. To check a download, put
`SHA256SUMS.txt` next to the jars and run:

```sh
sha256sum -c --ignore-missing SHA256SUMS.txt
```
