package com.restaurantos.modules.growth;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.growth.dto.GuestFeedbackRequest;
import com.restaurantos.modules.growth.service.GuestFeedbackService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
@RestController
public class GuestFeedbackController{
 private final GuestFeedbackService service;
 public GuestFeedbackController(GuestFeedbackService service){this.service=service;}
 @PostMapping("/api/v1/public/receipts/feedback")
 public ResponseEntity<ApiResponse<Void>> feedback(@Valid @RequestBody GuestFeedbackRequest request){
  service.submit(request);
  return ResponseEntity.ok().cacheControl(CacheControl.noStore())
   .body(ApiResponse.success("Feedback received. Only the first review is recorded.",null));
 }
}
