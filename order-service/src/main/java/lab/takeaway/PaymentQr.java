package lab.takeaway;

import com.google.zxing.*;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.Map;

final class PaymentQr {
  static String svg(String text) {
    try {
      var matrix =
          new QRCodeWriter()
              .encode(text, BarcodeFormat.QR_CODE, 256, 256, Map.of(EncodeHintType.MARGIN, 2));
      var output =
          new StringBuilder(
              "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 256 256\"><rect"
                  + " width=\"256\" height=\"256\" fill=\"white\"/><path fill=\"black\" d=\"");
      for (int y = 0; y < matrix.getHeight(); y++)
        for (int x = 0; x < matrix.getWidth(); x++)
          if (matrix.get(x, y))
            output.append('M').append(x).append(' ').append(y).append("h1v1h-1z");
      return output.append("\"/></svg>").toString();
    } catch (WriterException failure) {
      throw new OrderService.Problem("sandbox_qr_generation_failed", 502);
    }
  }
}
