package com.restaurantos.modules.growth;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.growth.dto.GuestFeedbackRequest;
import com.restaurantos.modules.growth.service.GuestFeedbackService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
@RestController
public class GuestFeedbackController{
 private final GuestFeedbackService service;
 public GuestFeedbackController(GuestFeedbackService service){this.service=service;}
 @PostMapping("/api/v1/public/receipts/feedback")
 public ApiResponse<Void> feedback(@Valid @RequestBody GuestFeedbackRequest request){
  service.submit(request);return ApiResponse.success("Feedback received. Only the first review for a visit is recorded.",null);
 }
}
