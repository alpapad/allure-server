// Modified by allure-server: the status colours come from theme.scss.
import "./styles.scss";
import { View } from "backbone.marionette";
import { scaleOrdinal } from "d3-scale";
import TrendChartView from "../../components/graph-trend-chart/TrendChartView";
import { className, regions } from "../../decorators/index";
import { values } from "../../utils/statuses";
import template from "./HistoryTrendWidgetView.hbs";

@regions({
  chart: ".history-trend__chart",
})
@className("history-trend")
class HistoryTrendWidgetView extends View {
  template = template;

  onRender() {
    this.showChildView(
      "chart",
      new TrendChartView({
        model: this.model,
        hideLines: true,
        hidePoints: true,
        colors: scaleOrdinal([
          "rgb(var(--status-failed))",
          "rgb(var(--status-broken))",
          "rgb(var(--status-passed))",
          "rgb(var(--status-skipped))",
          "rgb(var(--status-unknown))",
        ]).domain(values),
        keys: values,
      }),
    );
  }
}

export default HistoryTrendWidgetView;
