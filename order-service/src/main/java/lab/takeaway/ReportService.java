package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

@Service
public class ReportService {
  final CommerceData d;

  @org.springframework.beans.factory.annotation.Value("${takeaway.payment.mode:simulation_only}")
  String paymentMode;

  public ReportService(CommerceData d) {
    this.d = d;
  }

  public Map<String, Object> report(AccountUser user, LocalDate start, LocalDate end) {
    if (start == null
        || end == null
        || start.isAfter(end)
        || ChronoUnit.DAYS.between(start, end) > 30)
      throw new OrderService.Problem("report_range_must_be_1_to_31_days", 422);
    var days = new LinkedHashMap<String, Map<String, Object>>();
    for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("day", day.toString());
      for (String key :
          List.of(
              "orders",
              "paid_orders",
              "completed_orders",
              "customers",
              "gross_cents",
              "refund_cents",
              "net_cents")) row.put(key, 0L);
      days.put(day.toString(), row);
    }
    var from = start.atStartOfDay();
    var until = end.plusDays(1).atStartOfDay();
    for (var row :
        d.rows(
            "SELECT CAST(o.created_at AS DATE) AS report_day,COUNT(*) AS total,SUM(CASE WHEN"
                + " o.status='COMPLETED' THEN 1 ELSE 0 END) AS completed,COUNT(DISTINCT"
                + " c.customer_id) AS customers FROM orders o LEFT JOIN commerce_orders c ON"
                + " c.order_id=o.id WHERE o.shop_id=? AND o.created_at>=? AND o.created_at<? GROUP"
                + " BY CAST(o.created_at AS DATE)",
            user.shopId(),
            from,
            until)) {
      var day = days.get(text(row.get("report_day")));
      day.put("orders", number(row.get("total")));
      day.put("completed_orders", number(row.get("completed")));
      day.put("customers", number(row.get("customers")));
    }
    for (var row :
        d.rows(
            "SELECT CAST(p.created_at AS DATE) AS report_day,COUNT(*) AS total,SUM(p.amount_cents)"
                + " AS amount FROM payments p JOIN orders o ON o.id=p.order_id WHERE o.shop_id=?"
                + " AND p.created_at>=? AND p.created_at<? GROUP BY CAST(p.created_at AS DATE)",
            user.shopId(),
            from,
            until)) {
      var day = days.get(text(row.get("report_day")));
      day.put("paid_orders", number(row.get("total")));
      day.put("gross_cents", number(row.get("amount")));
    }
    for (var row :
        d.rows(
            "SELECT CAST(r.created_at AS DATE) AS report_day,SUM(r.amount_cents) AS amount FROM"
                + " refunds r JOIN orders o ON o.id=r.order_id WHERE o.shop_id=? AND"
                + " r.created_at>=? AND r.created_at<? GROUP BY CAST(r.created_at AS DATE)",
            user.shopId(),
            from,
            until))
      days.get(text(row.get("report_day"))).put("refund_cents", number(row.get("amount")));
    for (var day : days.values())
      day.put("net_cents", number(day.get("gross_cents")) - number(day.get("refund_cents")));
    var totals = new LinkedHashMap<String, Object>();
    for (String key :
        List.of(
            "orders",
            "paid_orders",
            "completed_orders",
            "gross_cents",
            "refund_cents",
            "net_cents"))
      totals.put(key, days.values().stream().mapToLong(day -> number(day.get(key))).sum());
    totals.put(
        "customers",
        d.db.queryForObject(
            "SELECT COUNT(DISTINCT c.customer_id) FROM commerce_orders c JOIN orders o ON"
                + " o.id=c.order_id WHERE o.shop_id=? AND o.created_at>=? AND o.created_at<?",
            Long.class,
            user.shopId(),
            from,
            until));
    var top =
        d.rows(
            "SELECT l.name,SUM(l.quantity) AS quantity,SUM(l.quantity*l.unit_cents) AS sales_cents"
                + " FROM commerce_order_lines l JOIN orders o ON o.id=l.order_id WHERE o.shop_id=?"
                + " AND o.status NOT IN ('UNPAID','CANCELLED','REJECTED') AND o.created_at>=? AND"
                + " o.created_at<? GROUP BY l.name ORDER BY quantity DESC,l.name LIMIT 10",
            user.shopId(),
            from,
            until);
    return Map.of(
        "start",
        start.toString(),
        "end",
        end.toString(),
        "timezone",
        "UTC",
        "days",
        new ArrayList<>(days.values()),
        "totals",
        totals,
        "top_items",
        top,
        "payment_mode",
        paymentMode,
        "definitions",
        "订单/客户按下单日统计，收款/退款按发生日统计；净额=收款-退款");
  }

  public byte[] excel(AccountUser user, LocalDate start, LocalDate end) {
    var data = report(user, start, end);
    try (var workbook = new XSSFWorkbook();
        var output = new ByteArrayOutputStream()) {
      var sheet = workbook.createSheet("营业统计");
      var header = sheet.createRow(0);
      String[] names = {"日期 UTC", "订单数", "支付笔数", "完成单数", "交易客户", "收款（元）", "退款（元）", "净额（元）"};
      var style = workbook.createCellStyle();
      var font = workbook.createFont();
      font.setBold(true);
      style.setFont(font);
      var currency = workbook.createCellStyle();
      currency.setDataFormat(workbook.createDataFormat().getFormat("0.00"));
      for (int i = 0; i < names.length; i++) {
        header.createCell(i).setCellValue(names[i]);
        header.getCell(i).setCellStyle(style);
        sheet.setColumnWidth(i, i == 0 ? 4200 : 3600);
      }
      int index = 1;
      for (var row : (List<Map<String, Object>>) data.get("days")) {
        var excel = sheet.createRow(index++);
        excel.createCell(0).setCellValue(text(row.get("day")));
        String[] keys = {
          "orders",
          "paid_orders",
          "completed_orders",
          "customers",
          "gross_cents",
          "refund_cents",
          "net_cents"
        };
        for (int i = 0; i < keys.length; i++) {
          var cell = excel.createCell(i + 1);
          cell.setCellValue(number(row.get(keys[i])) / (i >= 4 ? 100.0 : 1.0));
          if (i >= 4) cell.setCellStyle(currency);
        }
      }
      var total = sheet.createRow(index);
      total.createCell(0).setCellValue("合计");
      for (int i = 1; i < 8; i++) {
        var cell = total.createCell(i);
        if (i == 4)
          cell.setCellValue(number(((Map<String, Object>) data.get("totals")).get("customers")));
        else cell.setCellFormula("SUM(" + (char) ('A' + i) + "2:" + (char) ('A' + i) + index + ")");
        if (i >= 5) cell.setCellStyle(currency);
      }
      sheet.createFreezePane(1, 1);
      workbook.getCreationHelper().createFormulaEvaluator().evaluateAll();
      workbook.write(output);
      return output.toByteArray();
    } catch (Exception failure) {
      throw new IllegalStateException("report_export_failed", failure);
    }
  }
}
