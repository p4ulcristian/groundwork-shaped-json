# A big answer is read straight from the parsed JSON

> Changes [Each way is one walk](2026-10-22-each-way-is-one-walk.md), which had measured this step and left it out for the api's sake.

**Decision:** in the browser, `turn-parsed-json-into-shaped-data-or-errors` takes what `JSON.parse` made and makes shaped data from it in one walk. Clojure's plain maps and vectors in between are made only for the parts the walk leaves to malli, and for data it refuses, which goes the long way and gets the same errors, word for word. `parse-json-text` and `turn-parsed-json-into-data` go with it. They are the browser's only: the JVM's way in is not where the time goes.

The walk goes through maps, vectors, `:maybe`, `:or`, `:json`, refs and a `:map-of` whose keys are an `:enum` of keywords, and checks text, numbers, booleans and ids without properties itself.

**Why:** Iron Rainbow's customizer reads a catalog of about 8 MB. On a slow phone the page stood still for seconds while it was read. The 13 answers of one shop's page, in node on the same machine: 360 ms before, 129 ms now (`JSON.parse` alone is about 40 of it), every answer `=` to the old one.

**What holds it to the old way:** a test reads 32 texts by 16 shapes, and generated data for 14 of them, each also spoiled in many places, both ways, and compares the answers and the errors.

**The price:** three more functions in the browser's api, and a second walk to keep beside the first.
