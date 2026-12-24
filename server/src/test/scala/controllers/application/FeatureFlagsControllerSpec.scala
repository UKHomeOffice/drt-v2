package controllers.application

import actors.DrtParameters
import drt.shared.FeatureFlags
import org.scalatestplus.play.PlaySpec
import play.api.Configuration
import play.api.http.Status.OK
import play.api.libs.json.Json
import play.api.test.Helpers._
import play.api.test.{ FakeRequest, Helpers }
import services.arrivals.ViaFlightSplitsConfig
import uk.gov.homeoffice.drt.testsystem.MockDrtParameters

class FeatureFlagsControllerSpec extends PlaySpec {

  "FeatureFlagsController" should {

    "get list of feature flag" in {

      val module: TestDrtModule = new TestDrtModule() {
        override lazy val drtParameters: DrtParameters = new MockDrtParameters {
          override val useApiPaxNos = true
          override val enableToggleDisplayWaitTimes = true
          override val displayRedListInfo = true
          override val enableShiftPlanningChange = true
          override val enableStaffingPageWarnings = true
        }
      }

      val drtSystemInterface = module.provideDrtSystemInterface

      val controller = new FeatureFlagsController(Helpers.stubControllerComponents(), drtSystemInterface)

      val result = controller.getFeatureFlags.apply(FakeRequest().withHeaders(
        "X-Forwarded-Email" -> "test@test.com",
        "X-Forwarded-Preferred-Username" -> "test",
        "X-Forwarded-User" -> "test",
        "X-Forwarded-Groups" -> s"TEST"
      ))

      status(result) mustBe OK

      val jsonContent = Json.parse(contentAsString(result))
      val featureFlags = jsonContent.as[Map[String, Boolean]]

      featureFlags("useApiPaxNos") mustBe true
      featureFlags("displayWaitTimesToggle") mustBe true
      featureFlags("displayRedListInfo") mustBe true
      featureFlags("enableShiftPlanningChange") mustBe true
      featureFlags("enableStaffingPageWarnings") mustBe true
    }

    Seq(false, true).foreach { enabled =>
      s"expose the airport deployment's VIA split setting when enabled=$enabled" in {
        val module = new TestDrtModule()
        val drtSystemInterface = module.provideDrtSystemInterface
        val controller = new FeatureFlagsController(Helpers.stubControllerComponents(), drtSystemInterface) {
          override implicit val config: Configuration = drtSystemInterface.config ++
            Configuration(
              "feature-flags.enable-via-flight-splits" -> enabled,
              "feature-flags.via-min-api-coverage-percent" -> 80
            )
        }
        val result = controller.getFeatureFlags.apply(FakeRequest().withHeaders(
          "X-Forwarded-Email" -> "test@test.com",
          "X-Forwarded-Preferred-Username" -> "test",
          "X-Forwarded-User" -> "test",
          "X-Forwarded-Groups" -> "TEST"
        ))

        status(result) mustBe OK
        val flags = upickle.default.read[FeatureFlags](contentAsString(result))
        flags.enableViaFlightSplits mustBe enabled
        flags.viaMinApiCoveragePercent mustBe Some(80)
      }
    }

    "reject invalid coverage cutoffs instead of silently disabling the guard" in {
      Seq(0, 101, 79.5).foreach { cutoff =>
        intercept[play.api.PlayException] {
          ViaFlightSplitsConfig.minApiCoveragePercent(Configuration("feature-flags.via-min-api-coverage-percent" ->
            cutoff))
        }
      }
    }
  }
}
