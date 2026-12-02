package lab.takeaway;

import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiErrors {
  @ExceptionHandler(OrderService.Problem.class)
  ResponseEntity<Object> problem(OrderService.Problem e) {
    return ResponseEntity.status(e.status).body(Map.of("error", e.code));
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  ResponseEntity<Object> conflict(DataIntegrityViolationException e) {
    return ResponseEntity.status(409).body(Map.of("error", "data_conflict"));
  }
}
