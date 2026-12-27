# Java 25 and Clojure, on a small Debian
FROM clojure:temurin-25-tools-deps-1.12.8.1691-trixie-slim

# Run as an ordinary user, not root. 1000 is usually your own user's number on Ubuntu,
# so the site can write to the data folder.
RUN useradd --create-home --uid 1000 rider && mkdir /app && chown rider /app
USER rider
WORKDIR /app

# Download the libraries first. Docker reuses this step until deps.edn changes.
COPY --chown=rider deps.edn .
RUN clojure -P -M:run

COPY --chown=rider src src
COPY --chown=rider resources resources

ENV BIKE_GAPS_DATA=/data JDK_JAVA_OPTIONS=-Xmx256m
CMD ["clojure", "-M:run"]
