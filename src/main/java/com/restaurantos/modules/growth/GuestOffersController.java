package com.restaurantos.modules.growth;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.growth.service.GuestOffersService;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController
public class GuestOffersController{
 private final GuestOffersService service;public GuestOffersController(GuestOffersService service){this.service=service;}
 @GetMapping("/api/v1/public/qr/{qr}/offers") public ApiResponse<List<Map<String,Object>>> list(@PathVariable String qr){return ApiResponse.success("Offers",service.list(qr));}
}
