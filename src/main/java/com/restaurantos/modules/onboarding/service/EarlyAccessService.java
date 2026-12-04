package com.restaurantos.modules.onboarding.service;
import com.restaurantos.modules.onboarding.dto.EarlyAccessDto.*;
import java.util.*;
import org.springframework.security.core.Authentication;
public interface EarlyAccessService{
 Catalogue catalogue();
 void apply(Apply request);
 List<Application> list(int page);
 Settings settings();
 Settings update(SettingsUpdate request);
 Invitation invite(UUID id,Invite request,Authentication auth);
 void reject(UUID id);
 InvitationDetails details(InvitationProof request);
 Registered register(Redeem request);
}
