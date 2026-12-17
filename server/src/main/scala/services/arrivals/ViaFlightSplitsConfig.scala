package services.arrivals

import play.api.Configuration

object ViaFlightSplitsConfig {
  def minApiCoveragePercent(config: Configuration): Option[Int] = {
    val path = "feature-flags.via-min-api-coverage-percent"
    config.getOptional[Double](path).map { percent =>
      if (!percent.isWhole || percent < 1 || percent > 100)
        throw config.reportError(path, "Expected a whole percentage between 1 and 100")
      percent.toInt
    }
  }
}
